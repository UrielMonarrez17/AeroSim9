import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Agente Torre de Control. Cada recurso compartido tiene su propio cerrojo:
 *   1) Pista (zona critica, m de 10)        -> runwayLock
 *   2) Fila de abordaje (zona critica)      -> gateLock
 *   3) Pasarela (seccion critica, 1)        -> bridgeLock
 * Ademas crea los hilos de red: TorreServidor (recibe vuelos) y TorreCliente (envia vuelos).
 */
public class ControlTower extends Thread {
    public static final int MAX_RUNWAY = 10;
    private static final int MAX_CONNECTIONS = 32;
    private static final int CONNECT_TIMEOUT = 2000, READ_TIMEOUT = 5000;

    /** Estados del Agente Distribuido (el servidor de este nodo), como en el BPMN. */
    public enum NetStatus { LISTENING, RECEIVING, OK_SENT, WAIT_SENT, REJECT_SENT, STOPPED }
    private static final long EVENT_VISIBLE_NANOS = 800_000_000L;

    /** Como termino un envio: aceptado, nunca llego, o se perdio la respuesta y no se sabe. */
    enum Delivery { ACCEPTED, FAILED, UNCONFIRMED }

    public enum Status { MONITORING, HOLDING, ASSIGNING_RUNWAY, AUTHORIZING_TAKEOFF, STOPPED }

    private final String code;
    private final int runwayCapacity;
    private final long coordinationMillis, bridgeMillis, retryMillis;
    private volatile Status status = Status.MONITORING;

    // ===== 1. PISTA: zona critica de m aviones (m <= 10) =====
    private final ReentrantLock runwayLock = new ReentrantLock(true);
    private final Condition runwayChanged = runwayLock.newCondition();
    private final Set<Airplane> onRunway = new HashSet<>();
    private final List<Airplane> dockRequests = new ArrayList<>();
    private final List<Airplane> departureRequests = new ArrayList<>();
    private final Set<Airplane> granted = new HashSet<>();

    // ===== 2. FILA DE ABORDAJE y 3. PASARELA =====
    private final ReentrantLock gateLock = new ReentrantLock(true);
    private final Condition gateChanged = gateLock.newCondition();
    private final Deque<Client> readyQueue = new ArrayDeque<>();
    private final Set<Client> called = new HashSet<>();
    private final List<Client> bridgeWaiting = new ArrayList<>();
    private volatile Client bridgeCurrent = null;
    private final ReentrantLock bridgeLock = new ReentrantLock(true);

    // ===== 4. RED =====
    private volatile ServerSocket serverSocket;
    private volatile Thread serverThread;
    private final List<Thread> networkClientThreads = new ArrayList<>();
    private final List<Airplane> receivedAirplanes = new ArrayList<>();
    private final Set<Thread> connectionThreads = ConcurrentHashMap.newKeySet();
    private final Semaphore connectionSlots = new Semaphore(MAX_CONNECTIONS);
    private final Set<String> acceptedFlights = new HashSet<>(); // protegido por runwayLock
    private final Map<String, Integer> arrivingNameCounts = new HashMap<>(); // protegido por runwayLock
    private final int maxFailures;
    private final AtomicInteger flightsSent = new AtomicInteger();
    private final AtomicInteger flightsReceived = new AtomicInteger();
    private final AtomicInteger flightsHeld = new AtomicInteger();
    private final AtomicInteger flightsFailed = new AtomicInteger();
    private final AtomicInteger flightsUnconfirmed = new AtomicInteger();
    private final AtomicInteger flightsRejected = new AtomicInteger();
    private record NetEvent(NetStatus status, long nanos, String text) { }
    private volatile NetEvent lastReceived = null;
    private volatile String lastSent = "Sin envios";
    private volatile Consumer<Client> arrivalListener = c -> { };
    private volatile boolean migrationEnabled = false;
    private volatile IntSupplier migrationSeatsSupplier = () -> 1;
    private volatile LongSupplier migrationLoadSupplier = () -> 0L;
    private volatile Supplier<InetSocketAddress> migrationRouteSupplier = () -> null;
    private volatile Consumer<Airplane> planeMigratedOutListener = p -> { };

    public ControlTower(String code, int runwayCapacity, long coordinationMillis,
                        long bridgeMillis, long retryMillis) {
        this(code, runwayCapacity, coordinationMillis, bridgeMillis, retryMillis, 10);
    }

    /** maxFailures: fallas de conexion seguidas antes de rendirse (un WAIT no cuenta como falla). */
    public ControlTower(String code, int runwayCapacity, long coordinationMillis,
                        long bridgeMillis, long retryMillis, int maxFailures) {
        super("Torre-" + code);
        if (runwayCapacity < 1 || runwayCapacity > MAX_RUNWAY || coordinationMillis < 0
                || bridgeMillis < 0 || retryMillis < 1 || maxFailures < 1) {
            throw new IllegalArgumentException("Configuracion de torre invalida");
        }
        this.code = code;
        this.runwayCapacity = runwayCapacity;
        this.coordinationMillis = coordinationMillis;
        this.bridgeMillis = bridgeMillis;
        this.retryMillis = retryMillis;
        this.maxFailures = maxFailures;
    }

    // ===================================================================
    // HILO DE LA TORRE: atiende solicitudes de pista una por una
    // ===================================================================
    @Override
    public void run() {
        try {
            while (!isInterrupted()) {
                Airplane plane;
                boolean takeoff;
                runwayLock.lockInterruptibly();
                try {
                    // Espera hasta tener algo que pueda atender.
                    while (departureRequests.isEmpty()
                            && (dockRequests.isEmpty() || onRunway.size() >= runwayCapacity)) {
                        status = dockRequests.isEmpty() ? Status.MONITORING : Status.HOLDING;
                        runwayChanged.await();
                    }
                    // Los despegues van primero porque liberan pista.
                    takeoff = !departureRequests.isEmpty();
                    plane = (takeoff ? departureRequests : dockRequests).remove(0);
                    if (!takeoff) onRunway.add(plane); // reserva el lugar desde ya
                    status = takeoff ? Status.AUTHORIZING_TAKEOFF : Status.ASSIGNING_RUNWAY;
                } finally {
                    runwayLock.unlock();
                }

                Thread.sleep(coordinationMillis); // tiempo que tarda la torre en autorizar

                runwayLock.lockInterruptibly();
                try {
                    if (takeoff) onRunway.remove(plane);
                    if (plane.isAlive()) granted.add(plane);
                    runwayChanged.signalAll();
                } finally {
                    runwayLock.unlock();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            status = Status.STOPPED;
        }
    }

    // ===================================================================
    // 1. PISTA (los llama el hilo del AVION)
    // ===================================================================
    void requestDock(Airplane plane) throws InterruptedException {
        request(dockRequests, plane);
    }

    void requestDeparture(Airplane plane) throws InterruptedException {
        request(departureRequests, plane);
    }

    /** Deja la solicitud y espera (WAITING) hasta que el hilo de la torre la autorice. */
    private void request(List<Airplane> requests, Airplane plane) throws InterruptedException {
        runwayLock.lockInterruptibly();
        try {
            requests.add(plane);
            runwayChanged.signalAll();
            while (!granted.remove(plane)) runwayChanged.await();
        } finally {
            requests.remove(plane); // por si lo interrumpieron antes de ser atendido
            runwayLock.unlock();
        }
    }

    /** Libera el lugar sin pasar por la torre: vuelos que llegaron o aviones interrumpidos. */
    void leaveRunway(Airplane plane) {
        runwayLock.lock();
        try {
            dockRequests.remove(plane);
            departureRequests.remove(plane);
            granted.remove(plane);
            if (onRunway.remove(plane)) runwayChanged.signalAll();
        } finally {
            runwayLock.unlock();
        }
    }

    // ===================================================================
    // 2. FILA DE ABORDAJE y 3. PASARELA
    // ===================================================================

    /** Hilo del CLIENTE: se forma, cruza la pasarela y espera a bordo hasta llegar. */
    void board(Client client) throws InterruptedException {
        gateLock.lockInterruptibly();
        try {
            readyQueue.add(client);
            gateChanged.signalAll();
            while (!called.contains(client)) gateChanged.await();
            bridgeWaiting.add(client);
        } finally {
            gateLock.unlock();
        }

        try {
            bridgeLock.lockInterruptibly(); // SECCION CRITICA: un solo pasajero en la pasarela
            try {
                gateLock.lock();
                try {
                    bridgeWaiting.remove(client);
                    bridgeCurrent = client;
                    client.changeStatus(Client.Status.BOARDING);
                    gateChanged.signalAll();
                } finally {
                    gateLock.unlock();
                }
                Thread.sleep(bridgeMillis);
                // Se marca a bordo ANTES de soltar la pasarela: nunca hay dos en BOARDING.
                gateLock.lock();
                try {
                    client.changeStatus(Client.Status.ON_BOARD);
                    called.remove(client);
                    if (bridgeCurrent == client) bridgeCurrent = null;
                    gateChanged.signalAll();
                } finally {
                    gateLock.unlock();
                }
            } finally {
                bridgeLock.unlock();
            }
        } catch (InterruptedException e) {
            gateLock.lock();
            try {
                bridgeWaiting.remove(client);
                if (bridgeCurrent == client) bridgeCurrent = null;
            } finally {
                gateLock.unlock();
            }
            throw e;
        }

        awaitLanding(client);
    }

    /** Hilo del CLIENTE: duerme a bordo hasta que su avion aterrice. */
    void awaitLanding(Client client) throws InterruptedException {
        gateLock.lockInterruptibly();
        try {
            while (client.getStatus() == Client.Status.ON_BOARD
                    || client.getStatus() == Client.Status.FLYING) {
                gateChanged.await();
            }
        } finally {
            gateLock.unlock();
        }
    }

    /** Hilo del AVION (consumidor): toma al siguiente pasajero o null si se acabo el tiempo. */
    Client callPassenger(long timeoutNanos) throws InterruptedException {
        gateLock.lockInterruptibly();
        try {
            while (readyQueue.isEmpty()) {
                if (timeoutNanos <= 0) return null;
                timeoutNanos = gateChanged.awaitNanos(timeoutNanos);
            }
            Client client = readyQueue.poll();
            called.add(client);
            gateChanged.signalAll();
            return client;
        } finally {
            gateLock.unlock();
        }
    }

    /** Hilo del AVION: estacionado (sin ocupar pista) hasta que haya alguien en la fila. */
    void awaitPassengers() throws InterruptedException {
        gateLock.lockInterruptibly();
        try {
            while (readyQueue.isEmpty()) gateChanged.await();
        } finally {
            gateLock.unlock();
        }
    }

    /** Hilo del AVION: espera a que todos los llamados terminen de cruzar la pasarela. */
    void awaitOnBoard(List<Client> passengers) throws InterruptedException {
        gateLock.lockInterruptibly();
        try {
            while (passengers.stream().anyMatch(c -> c.getStatus() == Client.Status.READY_TO_BOARD
                    || c.getStatus() == Client.Status.BOARDING)) {
                gateChanged.await();
            }
            passengers.removeIf(c -> c.getStatus() != Client.Status.ON_BOARD);
        } finally {
            gateLock.unlock();
        }
    }

    /** Cambia a los pasajeros a bordo (despegue, aterrizaje, traslado) y los despierta. */
    void updatePassengers(List<Client> passengers, Client.Status next) {
        gateLock.lock();
        try {
            for (Client c : passengers) {
                if (c.getStatus() == Client.Status.ON_BOARD || c.getStatus() == Client.Status.FLYING) {
                    c.changeStatus(next);
                }
            }
            gateChanged.signalAll();
        } finally {
            gateLock.unlock();
        }
    }

    /** Cliente interrumpido: sale de la fila sin dejar basura. */
    void cancel(Client client) {
        gateLock.lock();
        try {
            readyQueue.remove(client);
            called.remove(client);
            bridgeWaiting.remove(client);
            gateChanged.signalAll();
        } finally {
            gateLock.unlock();
        }
    }

    // ===================================================================
    // 4. RED - agente servidor: recibe vuelos de otro nodo
    // ===================================================================
    public void startServer(int port) throws IOException {
        serverSocket = new ServerSocket(port); // falla aqui si el puerto esta ocupado
        Thread server = new Thread(this::listen, "TorreServidor-" + code);
        server.setDaemon(true);
        this.serverThread = server;
        server.start();
    }

    /** Solo acepta conexiones; cada una se atiende en su propio hilo (el fork() del diagrama). */
    private void listen() {
        while (!serverSocket.isClosed()) {
            try {
                Socket socket = serverSocket.accept();
                if (!connectionSlots.tryAcquire()) {
                    socket.close(); // demasiadas conexiones: el emisor reintentara
                    continue;
                }
                Thread handler = new Thread(() -> handle(socket), "TorreConexion-" + code);
                handler.setDaemon(true);
                connectionThreads.add(handler);
                handler.start();
            } catch (IOException e) {
                if (serverSocket.isClosed()) return;
            }
        }
    }

    /** Atiende UNA conexion. Pase lo que pase aqui, TorreServidor sigue escuchando. */
    private void handle(Socket socket) {
        try (socket) {
            socket.setSoTimeout(READ_TIMEOUT);
            String answer;
            try {
                ObjectInputStream in = new ObjectInputStream(socket.getInputStream());
                // Solo acepta FlightData y Strings, y con limite de tamano.
                in.setObjectInputFilter(ObjectInputFilter.Config.createFilter(
                        "maxdepth=3;maxarray=" + Airplane.MAX_SEATS + ";maxbytes=65536;"
                                + "Airplane$FlightData;java.lang.String;!*"));
                Airplane.FlightData data = (Airplane.FlightData) in.readObject();
                answer = data != null && data.isValid() ? receiveFlight(data) : "REJECT";
            } catch (java.net.SocketTimeoutException e) {
                return; // conexion muda: se cierra
            } catch (IOException | ClassNotFoundException | RuntimeException e) {
                answer = "REJECT";
            }
            if (answer.equals("REJECT")) {
                flightsRejected.incrementAndGet();
                received(NetStatus.REJECT_SENT, "REJECT: mensaje invalido");
            }
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeUTF(answer);
            out.flush();
            if (answer.equals("REJECT")) {
                // Cerrar con datos sin leer cortaria la conexion y el REJECT se perderia.
                socket.shutdownOutput();
                socket.setSoTimeout(500);
                socket.getInputStream().readNBytes(65536);
            }
        } catch (IOException ignored) {
            // El emisor se fue; si su vuelo ya se acepto, al reintentar recibira OK sin duplicarse.
        } finally {
            connectionThreads.remove(Thread.currentThread());
            connectionSlots.release();
        }
    }

    private void received(NetStatus status, String text) {
        lastReceived = new NetEvent(status, System.nanoTime(), text);
    }

    /** OK si se acepta (o ya se habia aceptado antes), WAIT si la pista esta llena. */
    private String receiveFlight(Airplane.FlightData data) {
        runwayLock.lock();
        try {
            String flight = data.origin + "-" + data.flightId;
            if (acceptedFlights.contains(data.uid)) { // repetido: no crea otro avion
                received(NetStatus.OK_SENT, "OK (repetido) a " + flight);
                return "OK";
            }
            if (onRunway.size() >= runwayCapacity) {
                flightsHeld.incrementAndGet();
                received(NetStatus.WAIT_SENT, "WAIT a " + flight + ": pista llena");
                return "WAIT";
            }
            int seq = arrivingNameCounts.merge(flight, 1, Integer::sum);
            String planeName = "Avion-" + flight + (seq > 1 ? "#" + seq : "");
            Airplane arriving = new Airplane(data, this, planeName);
            acceptedFlights.add(data.uid);
            onRunway.add(arriving);
            receivedAirplanes.add(arriving);
            flightsReceived.incrementAndGet();
            received(NetStatus.OK_SENT, "OK a " + flight + " (" + data.passengers.length + " pasajeros)");
            arriving.start(); // antes de responder: si se pierde el OK, la pista no queda apartada
            return "OK";
        } finally {
            runwayLock.unlock();
        }
    }

    // ===================================================================
    // 5. RED - agente cliente: envia un vuelo y reintenta si le dicen WAIT
    // ===================================================================
    FutureTask<Delivery> sendFlight(Airplane.FlightData data, String host, int port) {
        FutureTask<Delivery> task = new FutureTask<>(() -> transmit(data, host, port));
        Thread client = new Thread(task, "TorreCliente-" + code + "-" + data.flightId);
        synchronized (networkClientThreads) {
            networkClientThreads.add(client);
        }
        client.start();
        return task;
    }

    private Delivery transmit(Airplane.FlightData data, String host, int port) throws InterruptedException {
        boolean mayHaveArrived = false; // se envio pero alguna respuesta se perdio
        int failures = 0;
        while (true) {
            boolean written = false;
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT);
                socket.setSoTimeout(READ_TIMEOUT);
                written = true; // desde aqui el otro nodo pudo haberlo recibido
                ObjectOutputStream out = new ObjectOutputStream(socket.getOutputStream());
                out.writeObject(data);
                out.flush();
                String answer = new DataInputStream(socket.getInputStream()).readUTF();
                lastSent = answer + " de " + host + ":" + port;
                if (answer.equals("OK")) {
                    flightsSent.incrementAndGet();
                    return Delivery.ACCEPTED;
                }
                if (!answer.equals("WAIT")) break; // REJECT: reintentar no sirve
                failures = 0; // WAIT: el nodo vive, solo no hay pista
            } catch (IOException e) {
                mayHaveArrived |= written;
                lastSent = "Sin respuesta de " + host + ":" + port;
                if (++failures >= maxFailures) break;
            }
            Thread.sleep(retryMillis);
        }
        (mayHaveArrived ? flightsUnconfirmed : flightsFailed).incrementAndGet();
        return mayHaveArrived ? Delivery.UNCONFIRMED : Delivery.FAILED;
    }

    public void shutdown() {
        interrupt();
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
    }

    // ===================================================================
    // 6. CONTEOS PARA LOS TABLEROS
    // ===================================================================
    public String getCode() { return code; }
    public Status getStatus() { return status; }
    public int getRunwayCapacity() { return runwayCapacity; }

    public int getPlanesOnRunway() {
        runwayLock.lock();
        try { return onRunway.size(); } finally { runwayLock.unlock(); }
    }

    public List<Airplane> getPlanesOnRunwaySnapshot() {
        runwayLock.lock();
        try { return new ArrayList<>(onRunway); } finally { runwayLock.unlock(); }
    }

    public int getPlanesWaitingRunway() {
        runwayLock.lock();
        try { return dockRequests.size(); } finally { runwayLock.unlock(); }
    }

    public List<Airplane> getPlanesWaitingRunwaySnapshot() {
        runwayLock.lock();
        try { return new ArrayList<>(dockRequests); } finally { runwayLock.unlock(); }
    }

    public List<Airplane> getPlanesWaitingTakeoffSnapshot() {
        runwayLock.lock();
        try { return new ArrayList<>(departureRequests); } finally { runwayLock.unlock(); }
    }

    public int getPassengersWaitingToBoard() {
        gateLock.lock();
        try { return readyQueue.size(); } finally { gateLock.unlock(); }
    }

    public List<Client> getPassengersWaitingSnapshot() {
        gateLock.lock();
        try { return new ArrayList<>(readyQueue); } finally { gateLock.unlock(); }
    }

    public int getPassengersWaitingBridge() { return bridgeLock.getQueueLength(); }

    public List<Client> getBridgeWaitingSnapshot() {
        gateLock.lock();
        try { return new ArrayList<>(bridgeWaiting); } finally { gateLock.unlock(); }
    }

    public Client getBridgeCurrent() { return bridgeCurrent; }

    public boolean isBridgeBusy() { return bridgeLock.isLocked(); }
    public int getFlightsSent() { return flightsSent.get(); }
    public int getFlightsReceived() { return flightsReceived.get(); }
    public int getFlightsHeld() { return flightsHeld.get(); }
    public int getFlightsFailed() { return flightsFailed.get(); }
    public int getFlightsUnconfirmed() { return flightsUnconfirmed.get(); }

    /** Avisa a la ventana de cada pasajero que revive en este nodo, para que salga en las tablas. */
    public void setArrivalListener(Consumer<Client> listener) { arrivalListener = listener; }
    void passengerArrived(Client client) { arrivalListener.accept(client); }

    /** OK, WAIT y REJECT duran milisegundos: se dejan visibles un momento para los tableros. */
    public NetStatus getNetStatus() {
        if (!isListening()) return NetStatus.STOPPED;
        NetEvent e = lastReceived;
        if (e != null && System.nanoTime() - e.nanos() < EVENT_VISIBLE_NANOS) return e.status();
        return connectionThreads.isEmpty() ? NetStatus.LISTENING : NetStatus.RECEIVING;
    }

    public String getLastReceivedText() {
        NetEvent e = lastReceived;
        return e == null ? "Sin vuelos entrantes" : e.text();
    }
    public String getLastSentText() { return lastSent; }
    public int getFlightsRejected() { return flightsRejected.get(); }

    public int getActiveSends() {
        synchronized (networkClientThreads) {
            return (int) networkClientThreads.stream().filter(Thread::isAlive).count();
        }
    }

    public List<Airplane> getRunwaySnapshot() {
        runwayLock.lock();
        try { return new ArrayList<>(onRunway); } finally { runwayLock.unlock(); }
    }

    /** true mientras el hilo TorreServidor siga atendiendo conexiones. */
    public boolean isListening() { return serverThread != null && serverThread.isAlive(); }

    public List<Airplane> getReceivedAirplanes() {
        runwayLock.lock();
        try { return new ArrayList<>(receivedAirplanes); }
        finally { runwayLock.unlock(); }
    }

    /** Activa transferencia real entre nodos para Window: al aceptarse sale del origen y queda activo en destino. */
    public void enableAirplaneMigration(IntSupplier seatsSupplier, LongSupplier loadMillisSupplier,
                                        Supplier<InetSocketAddress> routeSupplier,
                                        Consumer<Airplane> onMigratedOut) {
        this.migrationSeatsSupplier = seatsSupplier != null ? seatsSupplier : () -> 1;
        this.migrationLoadSupplier = loadMillisSupplier != null ? loadMillisSupplier : () -> 0L;
        this.migrationRouteSupplier = routeSupplier != null ? routeSupplier : () -> null;
        this.planeMigratedOutListener = onMigratedOut != null ? onMigratedOut : p -> { };
        this.migrationEnabled = true;
    }

    boolean isMigrationEnabled() { return migrationEnabled; }
    int getMigrationSeats() { return Math.max(1, Math.min(Airplane.MAX_SEATS, migrationSeatsSupplier.getAsInt())); }
    long getMigrationLoadMillis() { return Math.max(0L, migrationLoadSupplier.getAsLong()); }
    Supplier<InetSocketAddress> getMigrationRoute() { return migrationRouteSupplier; }

    void airplaneMigratedOut(Airplane plane) {
        runwayLock.lock();
        try {
            receivedAirplanes.remove(plane);
        } finally {
            runwayLock.unlock();
        }
        planeMigratedOutListener.accept(plane);
    }

    public List<Thread> getNetworkThreads() {
        List<Thread> list = new ArrayList<>();
        if (serverThread != null) list.add(serverThread);
        list.addAll(connectionThreads);
        synchronized (networkClientThreads) {
            list.addAll(networkClientThreads);
        }
        return list;
    }

    // ===================================================================
    // DEMO: dos aeropuertos en la misma computadora (CDMX envia a GDL)
    // ===================================================================
    public static void main(String[] args) throws Exception {
        ControlTower cdmx = new ControlTower("CDMX", 3, 100, 40, 300);
        ControlTower gdl = new ControlTower("GDL", 1, 100, 40, 300);
        gdl.startServer(5002);
        cdmx.start();
        gdl.start();

        SecurityArea security = new SecurityArea(15);
        Police police = new Police(1, security);
        police.start();
        Random random = new Random(9);
        List<Client> clients = new ArrayList<>();
        for (int i = 1; i <= 40; i++) {
            Client c = new Client(i, security, cdmx, 300, random);
            clients.add(c);
            c.start();
        }
        List<Airplane> planes = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            String destination = (i % 2 == 0) ? "localhost" : null; // pares van a GDL
            Airplane p = new Airplane(i, cdmx, 10, 2500, 800, destination, 5002);
            planes.add(p);
            p.start();
        }

        while (planes.stream().anyMatch(Thread::isAlive) || gdl.getPlanesOnRunway() > 0) {
            StringBuilder line = new StringBuilder();
            line.append(String.format("CDMX %-19s pista %d/%d espera %d | fila %2d | ",
                    cdmx.getStatus(), cdmx.getPlanesOnRunway(), cdmx.getRunwayCapacity(),
                    cdmx.getPlanesWaitingRunway(), cdmx.getPassengersWaitingToBoard()));
            for (Airplane p : planes) {
                line.append(String.format("%s:%s(%d) ", p.getName(), p.getStatus(), p.getPassengerCount()));
            }
            line.append(String.format("| GDL pista %d/%d", gdl.getPlanesOnRunway(), gdl.getRunwayCapacity()));
            System.out.println(line);
            Thread.sleep(400);
        }

        for (Client c : clients) c.interrupt();
        police.interrupt();
        cdmx.shutdown();
        gdl.shutdown();
        for (Client c : clients) c.join(1000);

        System.out.printf("%nGDL recibio %d vuelos (le pidio esperar a %d intentos)%n",
                gdl.getFlightsReceived(), gdl.getFlightsHeld());
        for (Client.Status s : Client.Status.values()) {
            long n = clients.stream().filter(c -> c.getStatus() == s).count();
            if (n > 0) System.out.println("  " + s + ": " + n);
        }
    }
}
