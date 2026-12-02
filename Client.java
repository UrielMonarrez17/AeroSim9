import java.util.Objects;
import java.util.Random;

/** Un solo tipo de pasajero: la condicion de terrorista no es otro agente. */
public class Client extends Thread {
    public static final double TERRORIST_PROBABILITY = 0.05;

    public enum Status {
        ARRIVING, WAITING, WAITING_FOR_INVESTIGATION, BEING_QUESTIONED, READY_TO_BOARD,
        ARRESTED, PROCESSED, CANCELLED,
        BOARDING, ON_BOARD, FLYING, ARRIVED, TRANSFERRED
    }

    private final SecurityArea security;
    private final ControlTower tower; // null = solo seguridad, sin abordar
    private final boolean terrorist;
    private final long waitingMillis;
    private volatile Status status = Status.ARRIVING;
    // Protegido por el cerrojo de SecurityArea.
    boolean reviewed;

    public Client(int id, SecurityArea security, long waitingMillis) {
        this(id, security, waitingMillis, new Random());
    }

    /** Random inyectable para reproducir la simulacion y probar el limite del 5%. */
    public Client(int id, SecurityArea security, long waitingMillis, Random random) {
        this(id, security, null, waitingMillis, random);
    }

    /** Cliente que, al salir de seguridad, se forma para abordar en la torre indicada. */
    public Client(int id, SecurityArea security, ControlTower tower, long waitingMillis, Random random) {
        super("Cliente-" + id);
        if (waitingMillis < 0) throw new IllegalArgumentException("Tiempo negativo");
        this.security = Objects.requireNonNull(security);
        this.tower = tower;
        this.waitingMillis = waitingMillis;
        this.terrorist = Objects.requireNonNull(random).nextDouble() < TERRORIST_PROBABILITY;
    }

    /** Pasajero que revive en este nodo: llego a bordo de un avion desde otro servidor. */
    Client(String name, boolean terrorist, ControlTower tower) {
        super(name);
        this.security = null; // ya paso seguridad en su aeropuerto de origen
        this.tower = Objects.requireNonNull(tower);
        this.waitingMillis = 0;
        this.terrorist = terrorist;
        this.status = Status.FLYING;
    }

    public boolean isTerrorist() { return terrorist; }
    public Status getStatus() { return status; }

    void changeStatus(Status next) { status = next; }

    @Override
    public void run() {
        try {
            if (security == null) {
                tower.awaitLanding(this);
                return;
            }
            security.enter(this);
            Thread.sleep(waitingMillis);
            security.finishWaiting(this);
            if (tower != null && status == Status.READY_TO_BOARD) tower.board(this);
        } catch (InterruptedException e) {
            if (security != null) security.cancel(this);
            else changeStatus(Status.CANCELLED);
            if (tower != null) tower.cancel(this);
            Thread.currentThread().interrupt();
        }
    }
}
