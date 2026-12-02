import java.awt.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.stream.Collectors;
import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumnModel;

// Tabla General de Agentes, Bufers y Secciones Criticas
public class TablaGeneral extends Tabla {
    private static final String TITLE = "Tablero General - Totales de Agentes, Búfers y Secciones Críticas";
    private static final String[] HEADERS = {
            "Categoría", "Agente / Búfer / Sección Crítica", "Cantidad / Capacidad en Tiempo Real", "Agentes Actuales"
    };

    private final SecurityArea security;
    private final ControlTower localTower;
    private final List<Client> clients;
    private final List<Police> allPolice;
    private final List<Police> activePolice;
    private final List<Airplane> localAirplanes;
    private final IntSupplier currentShiftSupplier;

    // Conexion con los agentes y recursos compartidos
    public TablaGeneral(SecurityArea security,
                        ControlTower localTower,
                        List<Client> clients, List<Police> allPolice,
                        List<Police> activePolice, List<Airplane> localAirplanes,
                        IntSupplier currentShiftSupplier,
                        int x, int y, int width, int height) {
        super(TITLE, HEADERS, x, y, width, height, 150);
        this.security = security;
        this.localTower = localTower;
        this.clients = clients;
        this.allPolice = allPolice;
        this.activePolice = activePolice;
        this.localAirplanes = localAirplanes;
        this.currentShiftSupplier = currentShiftSupplier;
        TableColumnModel cols = getTable().getColumnModel();
        cols.getColumn(0).setMaxWidth(110);
        cols.getColumn(1).setPreferredWidth(205);
        cols.getColumn(2).setPreferredWidth(215);
        cols.getColumn(3).setPreferredWidth(260);
        DefaultTableCellRenderer tooltipRenderer = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value,
                                                           boolean isSelected, boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                String text = value == null ? "" : value.toString();
                setToolTipText(text.isEmpty() ? null : "<html><body style='width:340px'>" + escapeHtml(text) + "</body></html>");
                return this;
            }
        };
        cols.getColumn(2).setCellRenderer(tooltipRenderer);
        cols.getColumn(3).setCellRenderer(tooltipRenderer);
    }

    // Llenado de datos de agentes y bufers
    @Override
    protected List<Object[]> buildRows() {
        List<Airplane> planes = new ArrayList<>(localAirplanes);
        planes.addAll(localTower.getReceivedAirplanes());

        List<Thread> distributedThreads = new ArrayList<>();
        distributedThreads.addAll(localTower.getNetworkThreads());

        long terrorists = clients.stream().filter(Client::isTerrorist).count();
        List<Airplane> activePlanes = planes.stream()
                .filter(Airplane::usesSeats)
                .toList();
        int seatsOccupied = activePlanes.stream().mapToInt(Airplane::getPassengerCount).sum();
        int activeSeatCapacity = Math.max(SimConfig.AIRPLANE_SEATS.getValue(),
                activePlanes.size() * SimConfig.AIRPLANE_SEATS.getValue());
        int currentShift = currentShiftSupplier.getAsInt();

        List<Client> waitingEnterList = security.getWaitingToEnterSnapshot();
        List<Client> waitingRoomList = security.getWaitingSnapshot();
        List<String> waitInvNames = security.getWaitingForInvestigationNames();
        List<String> inInvNames = security.getInvestigationAgentsSnapshot();
        List<Client> gateWaitList = localTower.getPassengersWaitingSnapshot();
        List<Airplane> waitRunwayList = localTower.getPlanesWaitingRunwaySnapshot();
        List<Airplane> onRunwayList = localTower.getPlanesOnRunwaySnapshot();
        List<Client> bridgeWaitList = localTower.getBridgeWaitingSnapshot();
        Client bridgeCurrent = localTower.getBridgeCurrent();
        int bridgeInside = bridgeCurrent != null ? 1 : (localTower.isBridgeBusy() ? 1 : 0);

        String aboardAgents = activePlanes.isEmpty() ? "Ninguno" : activePlanes.stream()
                .map(p -> p.getName() + ": [" + formatNames(p.getBoardedPassengerNames()) + "]")
                .collect(Collectors.joining("; "));

        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"Agente", "Agente <Cliente>",
                String.format("Hay %d agentes (%d estándar, %d terroristas)",
                        clients.size(), clients.size() - terrorists, terrorists),
                formatThreads(clients)});
        rows.add(new Object[]{"Agente", "Agente <Policía>",
                String.format("Hay %d agentes (%d activos en Turno #%d, %d fin de turno)",
                        allPolice.size(), activePolice.size(), currentShift, allPolice.size() - activePolice.size()),
                formatThreads(activePolice)});
        rows.add(new Object[]{"Agente", "Agente <Avión>",
                String.format("Hay %d (%d de otros nodos; envíos fallidos: %d, sin confirmar: %d)",
                        planes.size(), localTower.getReceivedAirplanes().size(),
                        localTower.getFlightsFailed(), localTower.getFlightsUnconfirmed()),
                formatThreads(planes)});
        rows.add(new Object[]{"Agente", "Agente <Torre de Control>",
                String.format("Hay 1 agente local (%s)", localTower.getCode()),
                localTower.getName() + " (" + localTower.getStatus() + ")"});
        rows.add(new Object[]{"Agente", "Agente <Distribuido>",
                String.format("Hay %d hilos (env: %d, rec: %d, WAIT: %d)",
                        distributedThreads.size(), localTower.getFlightsSent(),
                        localTower.getFlightsReceived(), localTower.getFlightsHeld()),
                formatThreads(distributedThreads)});

        rows.add(new Object[]{"Espera Búfer", "Búfer <Sala de Espera>",
                String.format("Hay %d agentes esperando por entrar", waitingEnterList.size()),
                formatThreads(waitingEnterList)});
        rows.add(new Object[]{"En Búfer", "Búfer <Sala de Espera>",
                String.format("Hay %d / %d (máx %d) agentes en el búfer",
                        waitingRoomList.size(), SimConfig.WAITING_ROOM.getValue(), SimConfig.WAITING_ROOM.getMax()),
                formatThreads(waitingRoomList)});

        rows.add(new Object[]{"Espera Búfer", "Búfer <Sala Interrogatorio>",
                String.format("Hay %d agentes esperando por entrar", waitInvNames.size()),
                formatNames(waitInvNames)});
        rows.add(new Object[]{"En Búfer", "Búfer <Sala Interrogatorio>",
                String.format("Hay %d / %d (máx %d) agentes en 1 sala",
                        inInvNames.size(), SimConfig.INTERROGATION_ROOM.getValue(), SimConfig.INTERROGATION_ROOM.getMax()),
                formatNames(inInvNames)});

        rows.add(new Object[]{"Espera Búfer", "Búfer <Asientos de Avión>",
                String.format("Hay %d agentes esperando por entrar", gateWaitList.size()),
                formatThreads(gateWaitList)});
        rows.add(new Object[]{"En Búfer", "Búfer <Asientos de Avión>",
                String.format("Hay %d / %d agentes a bordo (%d por avión, máx %d)",
                        seatsOccupied, activeSeatCapacity,
                        SimConfig.AIRPLANE_SEATS.getValue(), SimConfig.AIRPLANE_SEATS.getMax()),
                aboardAgents});

        rows.add(new Object[]{"Espera Búfer", "Búfer <Pista Torre de Control>",
                String.format("Hay %d aviones esperando por entrar a pista", waitRunwayList.size()),
                formatThreads(waitRunwayList)});
        rows.add(new Object[]{"En Búfer", "Búfer <Pista Torre de Control>",
                String.format("Hay %d / %d (máx %d) aviones en pista",
                        onRunwayList.size(), SimConfig.TOWER_RUNWAY.getValue(), SimConfig.TOWER_RUNWAY.getMax()),
                formatThreads(onRunwayList)});

        rows.add(new Object[]{"Espera Zona Crítica", "Zona Crítica <Pasarela Abordaje>",
                String.format("Hay %d agentes esperando por entrar a zona crítica",
                        Math.max(bridgeWaitList.size(), localTower.getPassengersWaitingBridge())),
                formatThreads(bridgeWaitList)});
        rows.add(new Object[]{"En Zona Crítica", "Zona Crítica <Pasarela Abordaje>",
                String.format("Hay %d / %d agentes en sección crítica",
                        bridgeInside, SimConfig.BOARDING_BRIDGE.getMax()),
                bridgeCurrent != null ? bridgeCurrent.getName() : "Ninguno"});

        return rows;
    }

    private static String formatThreads(List<? extends Thread> list) {
        if (list == null || list.isEmpty()) return "Ninguno";
        return list.stream().map(Thread::getName).collect(Collectors.joining(", "));
    }

    private static String formatNames(List<String> names) {
        if (names == null || names.isEmpty()) return "Ninguno";
        return String.join(", ", names);
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
