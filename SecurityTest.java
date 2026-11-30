import java.util.Random;
import java.util.function.BooleanSupplier;

/** Pruebas sin dependencias: java -cp build SecurityTest. */
public class SecurityTest {
    private static Random fixed(double value) {
        return new Random(1) {
            @Override public double nextDouble() { return value; }
        };
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) throw new AssertionError("Tiempo de espera agotado");
            Thread.sleep(1);
        }
    }

    public static void main(String[] args) throws Exception {
        checkInvestigationCapacity(1);
        checkInvestigationCapacity(2);
        SecurityArea area = new SecurityArea(2);
        check(new Client(1, area, 0, fixed(0.049999)).isTerrorist(), "Debajo de 5%");
        check(!new Client(2, area, 0, fixed(0.05)).isTerrorist(), "Limite de 5%");

        Client innocent = new Client(3, area, 150, fixed(0.8));
        Client suspect = new Client(4, area, 150, fixed(0.01));
        Police first = new Police(1, area, fixed(0), 1, 1, 50, 1, 2);
        Police second = new Police(2, area, fixed(0), 1, 1, 50, 1, 2);
        try {
            innocent.start(); suspect.start();
            await(() -> area.getOccupancy() == 2);
            first.start(); second.start();
            long deadline = System.nanoTime() + 3_000_000_000L;
            while (innocent.isAlive() || suspect.isAlive()) {
                check(System.nanoTime() < deadline, "Clientes bloqueados");
                // Lectura bajo el mismo cerrojo evita snapshots mezclados entre turnos.
                check(area.getInvestigationOccupancy() <= 1, "Dos clientes en investigacion");
                check(area.getOccupancy() <= 2, "Capacidad excedida");
                Thread.sleep(1);
            }
            check(innocent.getStatus() == Client.Status.READY_TO_BOARD, "Liberar inocente");
            check(suspect.getStatus() == Client.Status.PROCESSED, "Procesar terrorista");
            check(area.getOccupancy() == 0, "Liberar cupos");
        } finally {
            innocent.interrupt(); suspect.interrupt(); first.interrupt(); second.interrupt();
            innocent.join(1000); suspect.join(1000); first.join(1000); second.join(1000);
        }

        final SecurityArea single = new SecurityArea(1);
        Client held = new Client(5, single, 10000, fixed(0.01));
        Client blocked = new Client(6, single, 0, fixed(0.5));
        Police interrupted = new Police(3, single, fixed(0), 1, 1, 10000, 1, 2);
        try {
            held.start();
            await(() -> held.getStatus() == Client.Status.WAITING);
            blocked.start();
            await(() -> blocked.getState() == Thread.State.WAITING);
            check(blocked.getStatus() == Client.Status.ARRIVING, "Entrada debe esperar cupo");
            interrupted.start();
            await(() -> held.getStatus() == Client.Status.BEING_QUESTIONED);
            interrupted.interrupt(); interrupted.join(1000);
            check(!interrupted.isAlive(), "Policia debe detenerse");
            check(held.getStatus() == Client.Status.WAITING, "No dejar interrogatorio bloqueado");
            held.interrupt(); held.join(1000); blocked.join(1000);
            check(blocked.getStatus() == Client.Status.READY_TO_BOARD, "Desbloquear entrada");
            check(single.getOccupancy() == 0, "No perder cupos al cancelar");
        } finally {
            held.interrupt(); blocked.interrupt(); interrupted.interrupt();
            held.join(1000); blocked.join(1000); interrupted.join(1000);
        }

        Client undetected = new Client(7, new SecurityArea(1), 0, fixed(0.01));
        undetected.start(); undetected.join(1000);
        check(undetected.getStatus() == Client.Status.READY_TO_BOARD,
                "Terrorista no revisado sigue el flujo del cliente");
        System.out.println("OK: semaforo de 1 y 2 espacios, turnos, cancelacion, probabilidad y revision");
    }

    private static void checkInvestigationCapacity(int capacity) throws Exception {
        SecurityArea area = new SecurityArea(2, capacity);
        Client client = new Client(100, area, 0, fixed(0.01));
        // Entrada controlada: permite observar el acceso antes de iniciar la salida.
        area.enter(client);
        Police first = new Police(100, area, fixed(0), 1, 1, 10000, 1, 100);
        Police queued = new Police(101, area, fixed(0), 1, 1, 10000, 1, 100);
        Police replacement = new Police(102, area, fixed(0), 1, 1, 10000, 1, 100);
        Thread leaving = new Thread(() -> {
            try { area.finishWaiting(client); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        try {
            first.start();
            await(() -> first.getStatus() == (capacity == 1
                    ? Police.Status.WAITING_FOR_CLIENT : Police.Status.INVESTIGATING));
            check(area.getInvestigationBufferAgents() == capacity, "Ocupacion real del semaforo");
            check(area.getCurrentInvestigatingPolice() == first, "Policia ocupa el primer espacio");
            if (capacity == 1) {
                check(area.getCurrentQuestionedClient() == null, "Cliente no debe entrar con cupo 1");
                check(area.getInvestigationOccupancy() == 0, "No debe iniciar interrogatorio");
                check(client.getStatus() == Client.Status.WAITING_FOR_INVESTIGATION,
                        "Cliente debe esperar fuera");
            } else {
                check(area.getCurrentQuestionedClient() == client, "Pareja admitida con cupo 2");
                check(area.getInvestigationOccupancy() == 1, "Solo un cliente dentro");
            }
            leaving.start();
            await(() -> leaving.getState() == Thread.State.WAITING);
            check(client.getStatus() != Client.Status.READY_TO_BOARD, "No abordar durante revision pendiente");
            leaving.interrupt(); leaving.join(1000);

            int clientQueue = capacity == 1 ? 1 : 0;
            queued.start();
            await(() -> area.getWaitingForInvestigationCount() == clientQueue + 1);
            check(area.getInvestigationBufferAgents() == capacity, "Segundo policia debe esperar fuera");
            queued.endShift(); queued.join(1000);
            check(!queued.isAlive(), "Cancelar policia esperando sala");
            check(area.getWaitingForInvestigationCount() == clientQueue, "No dejar conteos fantasma");

            first.endShift(); first.join(1000);
            check(!first.isAlive(), "Cambio de turno libera al policia");
            check(area.getInvestigationBufferAgents() == 0, "Devolver todos los permisos adquiridos");
            check(area.getWaitingForInvestigationCount() == 0, "Liberar reserva del cliente");
            check(client.getStatus() == Client.Status.WAITING, "Cliente puede volver a esperar");

            replacement.start();
            await(() -> replacement.getStatus() == (capacity == 1
                    ? Police.Status.WAITING_FOR_CLIENT : Police.Status.INVESTIGATING));
            check(area.getInvestigationBufferAgents() == capacity, "Permisos reutilizables sin exceder cupo");
            if (capacity == 1) {
                area.cancel(client);
                await(() -> area.getInvestigationBufferAgents() == 0);
                check(client.getStatus() == Client.Status.CANCELLED, "No revivir cliente cancelado");
                check(area.getWaitingForInvestigationCount() == 0, "Cancelacion limpia la cola");
            }
        } finally {
            first.interrupt(); queued.interrupt(); replacement.interrupt(); leaving.interrupt();
            first.join(1000); queued.join(1000); replacement.join(1000); leaving.join(1000);
            area.cancel(client);
        }
    }
}
