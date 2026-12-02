import java.io.Serializable;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;

/** Agente Avion. Consume pasajeros de la fila de abordaje y ocupa un lugar en la pista. */
public class Airplane extends Thread {
    public static final int MAX_SEATS = 20;

    public enum Status {
        WAITING_RUNWAY, LOADING, TAKING_OFF, FLYING_LOCAL,
        SERIALIZING, IN_TRANSIT, WAITING_LANDING,
        LANDING, DISEMBARKING, RETURNING, PARKED, FINISHED,
        FLIGHT_CANCELLED, UNCONFIRMED // el otro nodo no lo recibio / no se sabe si lo recibio
    }

    /** Lo unico que viaja por la red: un Thread no se puede serializar. */
    public static class FlightData implements Serializable {
        private static final long serialVersionUID = 3L;
        final String uid = UUID.randomUUID().toString(); // identifica el vuelo aunque se reenvie
        final int flightId;
        final String origin;
        final String[] passengers;
        final boolean[] terrorist; // terrorist[i] corresponde a passengers[i]
        final long groundMillis;

        FlightData(int flightId, String origin, String[] passengers, boolean[] terrorist, long groundMillis) {
            this.flightId = flightId;
            this.origin = origin;
            this.passengers = passengers;
            this.terrorist = terrorist;
            this.groundMillis = groundMillis;
        }

        /** Los datos vienen de otra computadora: se revisan antes de usarlos. */
        boolean isValid() {
            if (uid == null || uid.length() != 36 || origin == null || origin.isBlank() || origin.length() > 100
                    || passengers == null || passengers.length > MAX_SEATS
                    || terrorist == null || terrorist.length != passengers.length
                    || groundMillis < 0 || groundMillis > 60000) return false;
            for (String name : passengers) if (name == null || name.length() > 200) return false;
            return true;
        }
    }

    private final int id;
    private final ControlTower tower;
    private int seats;
    private long loadTimeoutMillis;
    private final long flightMillis;
    private Supplier<InetSocketAddress> route; // destino de cada vuelo; null = local
    private boolean inService; // true = hace vuelos hasta que se cierre la simulacion
    private boolean migratedOut = false;
    private final FlightData arriving; // != null = vuelo que llego por la red
    private final List<Client> passengers = new CopyOnWriteArrayList<>();
    private volatile int passengerCount;
    private volatile Status status;
    private Status finalStatus = Status.FINISHED;

    /** Avion que sale de este aeropuerto y hace un solo vuelo. */
    public Airplane(int id, ControlTower tower, int seats, long loadTimeoutMillis,
                    long flightMillis, String destHost, int destPort) {
        this(id, tower, seats, loadTimeoutMillis, flightMillis,
                () -> destHost == null ? null : InetSocketAddress.createUnresolved(destHost, destPort), false);
    }

    /** Avion en servicio: hace varios vuelos y en cada uno pregunta su destino a route. */
    public Airplane(int id, ControlTower tower, int seats, long loadTimeoutMillis,
                    long flightMillis, Supplier<InetSocketAddress> route) {
        this(id, tower, seats, loadTimeoutMillis, flightMillis, route, true);
    }

    private Airplane(int id, ControlTower tower, int seats, long loadTimeoutMillis,
                     long flightMillis, Supplier<InetSocketAddress> route, boolean inService) {
        super("Avion-" + id);
        if (seats < 1 || seats > MAX_SEATS || loadTimeoutMillis < 0 || flightMillis < 0) {
            throw new IllegalArgumentException("Configuracion de avion invalida");
        }
        this.id = id;
        this.tower = Objects.requireNonNull(tower);
        this.seats = seats;
        this.loadTimeoutMillis = loadTimeoutMillis;
        this.flightMillis = flightMillis;
        this.route = Objects.requireNonNull(route);
        this.inService = inService;
        this.arriving = null;
        this.status = Status.WAITING_RUNWAY;
    }

    /** Avion que llega de otro nodo; la torre ya le aparto lugar en la pista. */
    Airplane(FlightData data, ControlTower tower) {
        this(data, tower, "Avion-" + data.origin + "-" + data.flightId);
    }

    Airplane(FlightData data, ControlTower tower, String threadName) {
        super(threadName);
        this.id = data.flightId;
        this.tower = tower;
        this.seats = data.passengers.length;
        this.loadTimeoutMillis = 0;
        this.flightMillis = data.groundMillis;
        this.route = () -> null;
        this.inService = false;
        this.arriving = data;
        this.passengerCount = data.passengers.length;
        for (int i = 0; i < data.passengers.length; i++) {
            passengers.add(new Client(data.origin + "/" + data.passengers[i], data.terrorist[i], tower));
        }
        this.status = Status.LANDING;
    }

    @Override
    public void run() {
        try {
            if (arriving != null) arriveFromNetwork();
            else operate();
        } catch (InterruptedException e) {
            tower.updatePassengers(passengers, Client.Status.CANCELLED);
            Thread.currentThread().interrupt();
        } finally {
            tower.leaveRunway(this); // nunca deja ocupado un lugar de pista
            status = finalStatus;
        }
    }

    /** Ciclo del avion: pista, carga, vuelo. En servicio lo repite; si no, hace un solo vuelo. */
    private void operate() throws InterruptedException {
        do {
            status = Status.WAITING_RUNWAY;
            tower.requestDock(this);
            status = Status.LOADING;
            load();
            if (inService && passengers.isEmpty()) {
                // Nadie abordo: se estaciona y libera la pista para no bloquear a otros aviones.
                tower.leaveRunway(this);
                status = Status.PARKED;
                tower.awaitPassengers();
                continue;
            }
            status = Status.TAKING_OFF;
            tower.requestDeparture(this);
            tower.updatePassengers(passengers, Client.Status.FLYING);
            InetSocketAddress dest = route.get();
            if (dest == null) flyLocal();
            else flyRemote(dest);
            if (migratedOut) break;
            if (inService) clearSeats();
        } while (inService);
    }

    private void clearSeats() {
        passengerCount = 0;
        passengers.clear();
    }

    /** Vuelo local: para aterrizar tambien necesita que la torre le de pista. */
    private void flyLocal() throws InterruptedException {
        status = Status.FLYING_LOCAL;
        Thread.sleep(flightMillis);
        status = Status.WAITING_LANDING;
        tower.requestDock(this);
        land();
        tower.leaveRunway(this);
    }

    private void flyRemote(InetSocketAddress dest) throws InterruptedException {
        status = Status.SERIALIZING;
        FlightData data = toFlightData();
        status = Status.IN_TRANSIT;
        FutureTask<ControlTower.Delivery> sending = tower.sendFlight(data, dest.getHostString(), dest.getPort());
        ControlTower.Delivery result;
        try {
            result = sending.get(); // espera a TorreCliente
        } catch (InterruptedException e) {
            sending.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            result = ControlTower.Delivery.UNCONFIRMED;
        }
        tower.updatePassengers(passengers, result == ControlTower.Delivery.FAILED
                ? Client.Status.CANCELLED : Client.Status.TRANSFERRED);
        if (result == ControlTower.Delivery.ACCEPTED && tower.isMigrationEnabled()) {
            migratedOut = true;
            clearSeats();
            finalStatus = Status.FINISHED;
            status = Status.FINISHED;
            tower.airplaneMigratedOut(this);
            return;
        }
        if (inService) {
            clearSeats();
            status = Status.RETURNING; // en el otro nodo aterriza y desembarca, y luego vuelve a su base
            Thread.sleep(result == ControlTower.Delivery.FAILED ? flightMillis : 3 * flightMillis);
        } else if (result == ControlTower.Delivery.FAILED) {
            finalStatus = Status.FLIGHT_CANCELLED;
        } else if (result == ControlTower.Delivery.UNCONFIRMED) {
            finalStatus = Status.UNCONFIRMED;
        }
    }

    /** Productor-consumidor: saca pasajeros hasta llenar asientos o vencer el tiempo. */
    private void load() throws InterruptedException {
        long deadline = System.nanoTime() + loadTimeoutMillis * 1_000_000L;
        while (passengers.size() < seats) {
            Client next = tower.callPassenger(deadline - System.nanoTime());
            if (next == null) break; // se acabo el tiempo
            passengers.add(next);
        }
        tower.awaitOnBoard(passengers);
        passengerCount = passengers.size();
    }

    /** Solo viajan los que siguen a bordo: un cliente cancelado no revive en el otro nodo. */
    private FlightData toFlightData() {
        List<Client> flying = passengers.stream().filter(c -> c.getStatus() == Client.Status.FLYING).toList();
        String[] names = new String[flying.size()];
        boolean[] terrorist = new boolean[flying.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = flying.get(i).getName();
            terrorist[i] = flying.get(i).isTerrorist();
        }
        return new FlightData(id, tower.getCode(), names, terrorist, flightMillis);
    }

    /** Vuelo recibido por la red: revive a sus pasajeros como hilos de este nodo y aterriza. */
    private void arriveFromNetwork() throws InterruptedException {
        for (Client c : passengers) {
            c.start();
            tower.passengerArrived(c);
        }
        land();
        if (tower.isMigrationEnabled()) {
            tower.leaveRunway(this);
            clearSeats();
            this.seats = tower.getMigrationSeats();
            this.loadTimeoutMillis = tower.getMigrationLoadMillis();
            this.route = tower.getMigrationRoute();
            this.inService = true;
            operate();
        }
    }

    private void land() throws InterruptedException {
        status = Status.LANDING;
        Thread.sleep(flightMillis);
        status = Status.DISEMBARKING;
        Thread.sleep(flightMillis);
        tower.updatePassengers(passengers, Client.Status.ARRIVED);
    }

    public Status getStatus() { return status; }
    public boolean isDone() {
        Status s = status;
        return s == Status.FINISHED || s == Status.FLIGHT_CANCELLED || s == Status.UNCONFIRMED;
    }
    /** Mientras carga cuenta en vivo a los que ya cruzaron la pasarela. */
    public int getPassengerCount() {
        if (status != Status.LOADING) return passengerCount;
        return (int) passengers.stream().filter(c -> c.getStatus() == Client.Status.ON_BOARD).count();
    }

    /** true desde que abre asientos hasta que termina de desembarcar. */
    public boolean usesSeats() {
        return switch (status) {
            case LOADING, TAKING_OFF, FLYING_LOCAL, SERIALIZING, IN_TRANSIT,
                 WAITING_LANDING, LANDING, DISEMBARKING -> true;
            default -> false;
        };
    }
    public int getSeats() { return seats; }

    /** Nombres de los pasajeros actualmente a bordo de este avion. */
    public List<String> getBoardedPassengerNames() {
        List<String> names = new ArrayList<>();
        Status st = status;
        for (Client c : passengers) {
            Client.Status cst = c.getStatus();
            if (st == Status.LOADING) {
                if (cst == Client.Status.ON_BOARD) names.add(c.getName());
            } else if (cst == Client.Status.ON_BOARD || cst == Client.Status.FLYING) {
                names.add(c.getName());
            }
        }
        return names;
    }
}
