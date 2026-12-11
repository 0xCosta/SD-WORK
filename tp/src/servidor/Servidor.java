package servidor;

import comum.AdminRMI;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Processo principal do servidor de leiloes em tempo real (Nivel Completo:
 * B1-B7, I1-I4, C1-C2).
 *
 * <p>
 * Inicializa a persistencia WAL, fecha leiloes vencidos durante paragens, cria
 * o registo
 * Java RMI interno, arranca o temporizador de fecho automatico e aceita
 * ligacoes TCP
 * concorrentes atraves de uma pool dinamica ({@code newCachedThreadPool}).
 * </p>
 *
 * @author Diogo Costa (8240696)
 * @author Jose Costa (8240748)
 */
public class Servidor {
    // Referencia estatica forte para evitar recolha pelo Garbage Collector do
    // objeto remoto RMI
    private static AdminRMIImpl adminServicoRef;

    /**
     * Implementacao do objeto remoto Java RMI que delega todas as operacoes
     * administrativas nos metodos sincronizados de {@link EstadoServidor}.
     */
    private static final class AdminRMIImpl extends UnicastRemoteObject implements AdminRMI {
        private static final long serialVersionUID = 1L;
        private final EstadoServidor estado;

        AdminRMIImpl(EstadoServidor estado) throws RemoteException {
            super();
            this.estado = estado;
        }

        @Override
        public List<String> listarLeiloes() {
            return estado.adminListarLeiloes();
        }

        @Override
        public List<String> listarUtilizadoresOnline() {
            return estado.adminListarUtilizadoresOnline();
        }

        @Override
        public String cancelarLeilao(int id) {
            return estado.adminCancelarLeilao(id);
        }
    }

    /**
     * Ponto de entrada do servidor de leiloes.
     *
     * @param args opcoes de linha de comandos ({@code --porto}, {@code --rmi},
     *             {@code --grupo},
     *             {@code --udp}, {@code --antisniping}, {@code --historico},
     *             {@code --rmi-host})
     * @throws Exception em caso de erro de configuracao, inicializacao de rede ou
     *                   persistencia
     */
    public static void main(String[] args) throws Exception {
        System.setProperty("java.net.preferIPv4Stack", "true");

        int portoTcp = 5050;
        int portoRmi = 5051;
        String grupoMulticast = "239.255.0.1";
        int portoUdp = 6060;
        int antiSnipingSeg = 30;
        String ficheiroHistorico = "historico.log";
        String rmiHost = "localhost";

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--porto":
                    portoTcp = Integer.parseInt(args[++i]);
                    break;
                case "--rmi":
                    portoRmi = Integer.parseInt(args[++i]);
                    break;
                case "--grupo":
                    grupoMulticast = args[++i];
                    break;
                case "--udp":
                    portoUdp = Integer.parseInt(args[++i]);
                    break;
                case "--antisniping":
                    antiSnipingSeg = Integer.parseInt(args[++i]);
                    break;
                case "--historico":
                    ficheiroHistorico = args[++i];
                    break;
                case "--rmi-host":
                    rmiHost = args[++i];
                    break;
                case "--ajuda":
                case "--help":
                    imprimirAjuda();
                    return;
                default:
                    System.err.println("Argumento desconhecido: " + args[i]);
                    imprimirAjuda();
                    System.exit(1);
            }
        }

        validarPorto(portoTcp, "TCP");
        validarPorto(portoRmi, "RMI");
        validarPorto(portoUdp, "UDP");
        if (portoTcp == portoRmi) {
            throw new IllegalArgumentException("O porto RMI deve ser diferente do porto TCP");
        }

        System.setProperty("java.rmi.server.hostname", rmiHost);

        Historico historico = new Historico(Path.of(ficheiroHistorico));
        DifusorMulticast difusor = new DifusorMulticast(grupoMulticast, portoUdp);
        EstadoServidor estado = new EstadoServidor(historico, difusor, antiSnipingSeg);

        historico.carregarEAbrir(estado);
        int fechadosNoArranque = estado.fecharLeiloesVencidos();
        if (fechadosNoArranque > 0) {
            System.out.println("[ARRANQUE] Fechados " + fechadosNoArranque + " leiloes vencidos durante a paragem.");
        }

        Registry registry = LocateRegistry.createRegistry(portoRmi);
        adminServicoRef = new AdminRMIImpl(estado);
        registry.rebind("LeiloesAdmin", adminServicoRef);

        ScheduledExecutorService temporizador = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "FechoAutomatico");
            t.setDaemon(true);
            return t;
        });
        temporizador.scheduleAtFixedRate(estado::fecharLeiloesVencidos, 100, 150, TimeUnit.MILLISECONDS);

        ExecutorService poolClientes = Executors.newCachedThreadPool();
        Set<Socket> socketsAtivos = ConcurrentHashMap.newKeySet();
        ServerSocket serverSocket = new ServerSocket(portoTcp);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            encerrarRecursos(serverSocket, socketsAtivos, poolClientes, temporizador, difusor, historico);
        }, "ShutdownServidor"));

        System.out.println("=== Servidor de Leiloes em Tempo Real ===");
        System.out.println("Porto TCP     : " + portoTcp);
        System.out.println("Java RMI      : " + rmiHost + ":" + portoRmi + " (servico LeiloesAdmin)");
        System.out.println("UDP Multicast : " + grupoMulticast + ":" + portoUdp);
        System.out.println("Anti-sniping  : " + antiSnipingSeg + " segundos");
        System.out.println("Historico     : " + Path.of(ficheiroHistorico).toAbsolutePath());
        System.out.println("Estado        : A aguardar ligacoes de clientes.");
        System.out.println("(prima Ctrl+C para encerrar)");

        try {
            while (!serverSocket.isClosed()) {
                Socket cliente = serverSocket.accept();
                socketsAtivos.add(cliente);
                poolClientes.execute(new AtendedorCliente(cliente, estado, socketsAtivos));
            }
        } catch (IOException e) {
            if (!serverSocket.isClosed()) {
                System.err.println("[SERVIDOR] Erro no ServerSocket: " + e.getMessage());
            }
        } finally {
            encerrarRecursos(serverSocket, socketsAtivos, poolClientes, temporizador, difusor, historico);
        }
    }

    /**
     * Encerra ordenadamente o {@link ServerSocket}, os sockets de clientes ativos,
     * o temporizador,
     * a pool de threads, o objeto remoto RMI, o difusor multicast e o ficheiro de
     * historico.
     *
     * @param serverSocket  socket principal do servidor
     * @param socketsAtivos conjunto de ligacoes TCP ativas
     * @param poolClientes  pool de threads de atendimento TCP
     * @param temporizador  executor agendado de fecho automatico
     * @param difusor       difusor UDP multicast
     * @param historico     gestor de persistencia em ficheiro
     */
    private static void encerrarRecursos(
            ServerSocket serverSocket,
            Set<Socket> socketsAtivos,
            ExecutorService poolClientes,
            ScheduledExecutorService temporizador,
            DifusorMulticast difusor,
            Historico historico) {
        try {
            if (!serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        for (Socket s : socketsAtivos) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        temporizador.shutdownNow();
        poolClientes.shutdownNow();
        if (adminServicoRef != null) {
            try {
                UnicastRemoteObject.unexportObject(adminServicoRef, true);
            } catch (Exception ignored) {
            }
        }
        difusor.close();
        try {
            historico.close();
        } catch (IOException ignored) {
        }
    }

    /**
     * Valida se o numero de porto cumpre os requisitos tecnicos (&gt;= 1024, &lt;=
     * 65535 e nunca 5000).
     *
     * @param porto numero de porto a validar
     * @param nome  etiqueta do protocolo para a mensagem de erro (ex.:
     *              {@code "TCP"}, {@code "RMI"}, {@code "UDP"})
     */
    private static void validarPorto(int porto, String nome) {
        if (porto < 1024 || porto > 65535 || porto == 5000) {
            throw new IllegalArgumentException(
                    "Porto " + nome + " invalido (" + porto + "): usar >= 1024 e nunca 5000.");
        }
    }

    /**
     * Imprime na consola a lista de opcoes de linha de comandos do servidor.
     */
    private static void imprimirAjuda() {
        System.out.println("Uso: java -Djava.net.preferIPv4Stack=true -cp out servidor.Servidor [opcoes]");
        System.out.println("  --porto <numero>        Porto TCP do servidor (omissao: 5050)");
        System.out.println("  --rmi <numero>          Porto do registo Java RMI (omissao: 5051)");
        System.out.println("  --grupo <endereco_ip>   Endereco do grupo UDP multicast (omissao: 239.255.0.1)");
        System.out.println("  --udp <numero>          Porto UDP multicast (omissao: 6060)");
        System.out.println("  --antisniping <segundos> Janela de prolongamento anti-sniping em segundos (omissao: 30)");
        System.out.println(
                "  --historico <ficheiro>  Caminho do ficheiro de historico persistente (omissao: historico.log)");
        System.out
                .println("  --rmi-host <hostname>   Endereco de rede anunciado pelo servico RMI (omissao: localhost)");
    }
}
