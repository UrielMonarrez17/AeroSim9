import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Pruebas sin dependencias de Avion, Torre de Control y la red (tarda unos 20 segundos):
 *   javac -encoding UTF-8 -d build *.java
 *   java -cp build AirportTest
 * Abre puertos TCP libres en localhost; no necesita otra computadora.
 */
public class AirportTest {
    interface Condition { boolean holds() throws Exception; }

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
        System.out.println("ok " + what);
    }

    static boolean until(Condition c, long millis) throws Exception {
        long end = System.nanoTime() + millis * 1_000_000;
        while (!c.holds()) {
            if (System.nanoTime() > end) return false;
            Thread.sleep(2);
        }
        return true;
    }

    static int port() throws Exception {
        try (ServerSocket s = new ServerSocket(0)) { return s.getLocalPort(); }
    }

    /** Cliente que sale de seguridad de inmediato; terrorista o no, segun se pida. */
    static Client pax(int id, ControlTower t, boolean terrorist) {
        Client c = new Client(id, new SecurityArea(2), t, 0, new Random(1) {
            @Override public double nextDouble() { return terrorist ? 0.01 : 0.9; }
        });
        c.start();
        return c;
    }

    static List<Client> group(int n, ControlTower t) {
        List<Client> l = new ArrayList<>();
        for (int i = 0; i < n; i++) l.add(pax(i, t, i == 1));
        return l;
    }

    static long count(List<Client> l, Client.Status s) {
        return l.stream().filter(c -> c.getStatus() == s).count();
    }

    static Airplane.FlightData fd(int id, String[] p, long ground) {
        return new Airplane.FlightData(id, "A", p, new boolean[p == null ? 0 : p.length], ground);
    }

    static void write(Socket s, Object o) throws Exception {
        ObjectOutputStream out = new ObjectOutputStream(s.getOutputStream());
        out.writeObject(o);
        out.flush();
    }

    /** Envia un objeto como lo haria otro nodo y devuelve la respuesta (OK, WAIT o REJECT). */
    static String send(int port, Object o) throws Exception {
        try (Socket s = new Socket("localhost", port)) {
            s.setSoTimeout(8000);
            write(s, o);
            return new DataInputStream(s.getInputStream()).readUTF();
        }
    }

    /** Intermediario que entrega el vuelo pero se "pierde" las primeras n respuestas. */
    static int proxy(int target, int lose) throws Exception {
        ServerSocket ss = new ServerSocket(0);
        Thread t = new Thread(() -> {
            int n = 0;
            while (true) {
                try (Socket in = ss.accept()) {
                    Object o = new ObjectInputStream(in.getInputStream()).readObject();
                    String answer = send(target, o);
                    if (n++ >= lose) new DataOutputStream(in.getOutputStream()).writeUTF(answer);
                } catch (Exception ignored) {
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    public static void main(String[] args) throws Exception {
        local();
        network();
        migration();
        System.out.println("OK: pista m de n, pasarela 1, asientos, red con fallas y migracion de pasajeros");
        System.exit(0); // los aviones en servicio y los servidores son hilos que no terminan solos
    }

    // ===== 1. Un solo aeropuerto: pista, pasarela, asientos y tiempo limite =====
    static void local() throws Exception {
        ControlTower t = new ControlTower("T1", 2, 20, 0, 50);
        t.start();
        List<Airplane> planes = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Airplane p = new Airplane(i, t, 1, 150, 10, null, 0);
            planes.add(p);
            p.start();
        }
        int maxSeen = 0, maxWaiting = 0;
        while (planes.stream().anyMatch(Thread::isAlive)) {
            maxSeen = Math.max(maxSeen, t.getPlanesOnRunway());
            maxWaiting = Math.max(maxWaiting, t.getPlanesWaitingRunway());
            Thread.sleep(1);
        }
        check(maxSeen == 2 && maxWaiting > 0, "pista m=2 con 5 aviones: nunca mas de 2, los demas esperan");
        check(t.getPlanesOnRunway() == 0, "pista libre al final");

        ControlTower t2 = new ControlTower("T2", 2, 10, 15, 50);
        t2.start();
        List<Client> clients = new ArrayList<>();
        for (int i = 0; i < 15; i++) clients.add(pax(i, t2, false));
        Airplane big = new Airplane(1, t2, 10, 3000, 50, null, 0), small = new Airplane(2, t2, 5, 3000, 50, null, 0);
        big.start();
        small.start();
        int onBridge = 0;
        while (clients.stream().anyMatch(Thread::isAlive) || big.isAlive() || small.isAlive()) {
            onBridge = Math.max(onBridge, (int) count(clients, Client.Status.BOARDING));
            Thread.sleep(1);
        }
        check(onBridge == 1, "pasarela: nunca dos pasajeros en BOARDING");
        check(big.getPassengerCount() == 10 && small.getPassengerCount() == 5, "asientos: sale con 10 y con 5");
        check(count(clients, Client.Status.ARRIVED) == 15, "los 15 llegan");

        ControlTower t3 = new ControlTower("T3", 1, 10, 5, 50);
        t3.start();
        List<Client> few = group(3, t3);
        Airplane wide = new Airplane(3, t3, 20, 400, 20, null, 0);
        long t0 = System.nanoTime();
        wide.start();
        wide.join(5000);
        check(wide.getPassengerCount() == 3 && System.nanoTime() - t0 >= 400_000_000L,
                "tiempo limite: avion de 20 despega con 3");
        for (Client c : few) c.join(2000);
        check(count(few, Client.Status.ARRIVED) == 3, "y esos 3 llegan");
    }

    // ===== 2. Red: datos invalidos, duplicados, respuestas perdidas, conexiones mudas, caidas =====
    static void network() throws Exception {
        ControlTower t = new ControlTower("B", 3, 10, 1, 50); int p = port(); t.startServer(p); t.start();
        String[] none = {};
        // 7 datos malos
        check(send(p, fd(1, null, 5)).equals("REJECT"), "pasajeros null rechazado");
        check(send(p, fd(1, new String[]{null}, 5)).equals("REJECT"), "nombre null rechazado");
        check(send(p, fd(1, none, -1)).equals("REJECT"), "tiempo negativo rechazado");
        check(send(p, fd(1, none, Long.MAX_VALUE)).equals("REJECT"), "tiempo enorme rechazado");
        check(send(p, fd(1, new String[21], 5)).equals("REJECT"), "21 pasajeros rechazado");
        check(send(p, "hola").equals("REJECT"), "String rechazado");
        check(send(p, new ArrayList<>(List.of(1))).equals("REJECT"), "clase ajena rechazada");
        try (Socket s = new Socket("localhost", p)) { s.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".getBytes()); check(new DataInputStream(s.getInputStream()).readUTF().equals("REJECT"), "basura rechazada"); }
        check(t.isListening() && t.getFlightsReceived() == 0 && t.getPlanesOnRunway() == 0, "servidor vivo y pista intacta");
        String[] full = new String[20]; Arrays.fill(full, "c");
        check(send(p, fd(2, full, 5)).equals("OK"), "20 pasajeros aceptado");
        check(send(p, new Airplane.FlightData(1, "A", new String[]{"x"}, null, 5)).equals("REJECT"), "terrorist null rechazado"); check(send(p, new Airplane.FlightData(1, "A", new String[]{"x"}, new boolean[2], 5)).equals("REJECT"), "largos distintos rechazado");
        // 8 duplicados, tambien simultaneos
        Airplane.FlightData d = fd(7, none, 5);
        ExecutorService ex = Executors.newFixedThreadPool(20); List<Future<String>> fs = new ArrayList<>();
        int before = t.getFlightsReceived();
        for (int i = 0; i < 20; i++) fs.add(ex.submit(() -> send(p, d)));
        for (Future<String> f : fs) if (!f.get().equals("OK")) throw new AssertionError("dup sin OK " + f.get());
        ex.shutdown();
        check(t.getFlightsReceived() == before + 1, "mismo vuelo 20 veces a la vez = 1 avion");
        check(send(p, fd(7, none, 5)).equals("OK") && t.getFlightsReceived() == before + 2, "otro vuelo con mismo numero si entra");
        // OK perdido
        int q = proxy(p, 2); before = t.getFlightsReceived();
        ControlTower o = new ControlTower("O", 3, 10, 1, 50, 4); o.start();
        Client c = pax(1, o, false); Airplane a = new Airplane(1, o, 1, 2000, 20, "localhost", q); a.start(); a.join(6000); c.join(1000);
        check(a.getStatus() == Airplane.Status.FINISHED && c.getStatus() == Client.Status.TRANSFERRED && t.getFlightsReceived() == before + 1, "OK perdido 2 veces: llega y no se duplica");
        // sin confirmar
        q = proxy(p, 999); c = pax(2, o, false); a = new Airplane(2, o, 1, 2000, 20, "localhost", q); a.start(); a.join(8000); c.join(1000);
        check(a.getStatus() == Airplane.Status.UNCONFIRMED && c.getStatus() == Client.Status.TRANSFERRED, "OK siempre perdido: UNCONFIRMED");
        // 6 cliente que se va sin leer respuesta
        for (int i = 0; i < 10; i++) try (Socket s = new Socket("localhost", p)) { s.setSoLinger(true, 0); write(s, fd(50 + i, none, 5)); Thread.sleep(40); }
        check(until(() -> t.getPlanesOnRunway() == 0, 3000), "conexion cortada no deja pista apartada");
        // 9 mudas
        List<Socket> idle = new ArrayList<>(); for (int i = 0; i < 20; i++) idle.add(new Socket("localhost", p));
        long t0 = System.nanoTime(); check(send(p, fd(90, none, 5)).equals("OK") && System.nanoTime() - t0 < 1000000000L, "20 mudas no bloquean (ms=" + (System.nanoTime() - t0) / 1000000 + ")");
        for (int i = 0; i < 20; i++) idle.add(new Socket("localhost", p));
        Thread.sleep(300);
        check(t.getNetworkThreads().size() <= 33, "maximo 32 conexiones a la vez");
        check(until(() -> t.getNetworkThreads().size() == 1, 8000), "las mudas se cierran solas");
        check(send(p, fd(91, none, 5)).equals("OK"), "y el servidor sigue recibiendo");
        // 10 destino caido
        c = pax(3, o, false); t0 = System.nanoTime(); a = new Airplane(3, o, 1, 2000, 20, "localhost", port()); a.start(); a.join(30000); c.join(1000);
        check(a.getStatus() == Airplane.Status.FLIGHT_CANCELLED && c.getStatus() == Client.Status.CANCELLED, "destino caido: cancela (ms=" + (System.nanoTime() - t0) / 1000000 + ")");
        // WAIT mas largo que el limite de fallas
        ControlTower w = new ControlTower("W", 1, 10, 1, 50); int wp = port(); w.startServer(wp); w.start();
        send(wp, fd(1, none, 800));
        a = new Airplane(4, o, 1, 10, 20, "localhost", wp); a.start(); a.join(8000);
        check(a.getStatus() == Airplane.Status.FINISHED && w.getFlightsHeld() > 4, "WAIT x" + w.getFlightsHeld() + " con limite 4 no cancela");
        // destino que aparece tarde
        int lp = port(); ControlTower o2 = new ControlTower("O2", 3, 10, 1, 300, 30); o2.start();
        a = new Airplane(5, o2, 1, 10, 20, "localhost", lp); a.start(); Thread.sleep(1500);
        ControlTower late = new ControlTower("L", 1, 10, 1, 50); late.startServer(lp); a.join(15000);
        check(a.getStatus() == Airplane.Status.FINISHED && late.getFlightsReceived() == 1, "destino que arranca tarde si recibe");
        // interrumpir en transito
        a = new Airplane(6, o2, 1, 10, 20, "localhost", port()); a.start(); Airplane a6 = a;
        until(() -> a6.getStatus() == Airplane.Status.IN_TRANSIT, 3000); a.interrupt(); a.join(2000);
        check(!a.isAlive() && until(() -> o2.getNetworkThreads().stream().noneMatch(Thread::isAlive), 6000), "interrumpir detiene avion y TorreCliente");
    }

    // ===== 3. Migracion: pasajeros que reviven, aterrizaje con pista, varios vuelos, cruce =====
    static void migration() throws Exception {
        // 4 y 5: reviven, con su atributo, y terminan
        ControlTower a = new ControlTower("A", 2, 5, 1, 20, 3), b = new ControlTower("B", 2, 5, 1, 20, 3);
        int pb = port(); b.startServer(pb); a.start(); b.start();
        List<Client> got = new CopyOnWriteArrayList<>(); b.setArrivalListener(got::add);
        List<Client> src = group(5, a);
        Airplane p = new Airplane(1, a, 5, 2000, 300, "localhost", pb); p.start();
        check(until(() -> got.size() == 5, 5000), "5 pasajeros reviven en destino");
        check(until(() -> got.stream().allMatch(c -> c.getState() == Thread.State.WAITING), 500) && count(got, Client.Status.FLYING) == 5, "son hilos vivos, dormidos a bordo (WAITING, FLYING)");
        check(got.stream().filter(Client::isTerrorist).count() == 1 && got.stream().anyMatch(c -> c.isTerrorist() && c.getName().equals("A/Cliente-1")), "el terrorista sigue siendo el mismo");
        for (Client c : got) c.join(3000);
        for (Client c : src) c.join(3000);
        check(count(got, Client.Status.ARRIVED) == 5 && got.stream().noneMatch(Thread::isAlive), "desembarcan: ARRIVED y terminan");
        check(count(src, Client.Status.TRANSFERRED) == 5 && src.stream().noneMatch(Thread::isAlive), "en origen quedan TRANSFERRED y terminan");
        // interrumpir avion que llega
        got.clear(); src = group(2, a); p = new Airplane(2, a, 2, 2000, 3000, "localhost", pb); p.start();
        check(until(() -> got.size() == 2, 4000), "llega segundo vuelo");
        b.getReceivedAirplanes().get(1).interrupt();
        for (Client c : got) c.join(2000);
        check(count(got, Client.Status.CANCELLED) == 2 && b.getPlanesOnRunway() == 0, "interrumpir avion que llega: cancela y libera pista");
        // 13 asientos en vivo
        ControlTower l = new ControlTower("L", 1, 5, 60, 20); l.start(); src = group(6, l);
        p = new Airplane(3, l, 6, 3000, 30, null, 0); p.start();
        TreeSet<Integer> seen = new TreeSet<>(); Airplane q = p;
        until(() -> { if (q.getStatus() == Airplane.Status.LOADING) seen.add(q.getPassengerCount()); return !q.isAlive(); }, 6000);
        check(seen.containsAll(List.of(1, 2, 3, 4, 5)), "asientos suben en vivo " + seen);
        check(count(src, Client.Status.ARRIVED) == 6, "y llegan los 6");
        // 11 aterrizaje local pide pista
        ControlTower r = new ControlTower("R", 1, 5, 1, 20); r.start();
        p = new Airplane(4, r, 1, 10, 200, null, 0); p.start(); Airplane p4 = p;
        check(until(() -> p4.getStatus() == Airplane.Status.FLYING_LOCAL, 2000) && r.getPlanesOnRunway() == 0, "volando no ocupa pista");
        Client w = pax(1, r, false);
        Airplane blocker = new Airplane(5, r, 20, 1500, 10, null, 0); blocker.start();
        check(until(() -> p4.getStatus() == Airplane.Status.WAITING_LANDING && r.getStatus() == ControlTower.Status.HOLDING, 1000), "pista llena: avion espera para aterrizar, torre HOLDING");
        Set<Airplane.Status> st = new HashSet<>(); int[] max = {0};
        check(until(() -> { max[0] = Math.max(max[0], r.getPlanesOnRunway()); st.add(p4.getStatus()); return !p4.isAlive() && !blocker.isAlive(); }, 8000) && max[0] == 1 && st.contains(Airplane.Status.LANDING), "aterriza al liberarse, nunca mas de 1 en pista");
        check(r.getPlanesOnRunway() == 0, "pista libre al final");
        // 12 varios vuelos: 1 avion de 2 asientos, 7 clientes + 1 tardio
        ControlTower s = new ControlTower("S", 1, 2, 1, 20); s.start(); src = group(7, s);
        Airplane svc = new Airplane(6, s, 2, 100, 20, () -> null); svc.start();
        for (Client c : src) c.join(5000);
        check(count(src, Client.Status.ARRIVED) == 7, "1 avion de 2 asientos lleva a 7 clientes");
        check(until(() -> svc.getStatus() == Airplane.Status.PARKED && s.getPlanesOnRunway() == 0, 3000), "sin pasajeros se estaciona y suelta la pista");
        Client late = pax(50, s, false); late.join(3000);
        check(late.getStatus() == Client.Status.ARRIVED, "y vuelve a salir con un cliente tardio");
        until(() -> svc.getStatus() == Airplane.Status.PARKED, 3000); svc.interrupt(); svc.join(1000);
        check(!svc.isAlive(), "interrumpir estacionado lo termina");
        // destino caido en servicio: el avion sobrevive
        int[] n = {0}; int dead = port();
        Airplane sv = new Airplane(7, a, 1, 100, 20, () -> n[0]++ == 0 ? InetSocketAddress.createUnresolved("localhost", dead) : null);
        Client c1 = pax(1, a, false); until(() -> a.getPassengersWaitingToBoard() == 1, 1000); Client c2 = pax(2, a, false); sv.start();
        c1.join(8000); c2.join(8000);
        check(c1.getStatus() == Client.Status.CANCELLED && c2.getStatus() == Client.Status.ARRIVED && a.getFlightsFailed() == 1, "vuelo fallido: cancela ese y sigue volando");
        sv.interrupt();
        // interbloqueo: dos nodos, pista 1, 3 aviones c/u, 100% remotos cruzados
        for (int round = 1; round <= 3; round++) {
            ControlTower m = new ControlTower("M", 1, 2, 1, 20, 50), k = new ControlTower("K", 1, 2, 1, 20, 50);
            int pm = port(); m.startServer(pm); int pk = port(); k.startServer(pk); m.start(); k.start();
            List<Client> am = new CopyOnWriteArrayList<>(), ak = new CopyOnWriteArrayList<>();
            m.setArrivalListener(am::add); k.setArrivalListener(ak::add);
            List<Client> cm = group(30, m), ck = group(30, k); List<Airplane> fl = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                fl.add(new Airplane(i, m, 4, 60, 10, () -> InetSocketAddress.createUnresolved("localhost", pk)));
                fl.add(new Airplane(i, k, 4, 60, 10, () -> InetSocketAddress.createUnresolved("localhost", pm)));
            }
            fl.forEach(Thread::start);
            boolean over = false; boolean done = false; long end = System.nanoTime() + 40_000_000_000L;
            while (!done && System.nanoTime() < end) {
                over |= m.getPlanesOnRunway() > 1 || k.getPlanesOnRunway() > 1;
                done = cm.stream().noneMatch(Thread::isAlive) && ck.stream().noneMatch(Thread::isAlive)
                        && am.size() == 30 && ak.size() == 30 && count(am, Client.Status.ARRIVED) == 30 && count(ak, Client.Status.ARRIVED) == 30;
                Thread.sleep(1);
            }
            check(done && !over, "cruce ronda " + round + ": 60 clientes cruzan sin bloqueo ni duplicados (llegan " + ak.size() + "+" + am.size() + ")");
            check(new HashSet<>(ak.stream().map(Thread::getName).toList()).size() == 30, "30 nombres distintos");
            fl.forEach(Thread::interrupt); for (Airplane f : fl) f.join(2000);
            m.shutdown(); k.shutdown();
        }
    }
}
