
public class Main {

    // Punto de entrada. Opcional, para prellenar el nodo: Main <nombre> <puerto> <ip:puerto,ip:puerto>
    public static void main(String[] args) {
        if (args.length > 0) Window.nodeName = args[0];
        if (args.length > 1) SimConfig.NODE_PORT.setFromText(args[1], "Puerto del nodo");
        if (args.length > 2) Window.destinationsText = args[2];
        Window.showConfigurationWindow();
    }
}
