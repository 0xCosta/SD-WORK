package servidor;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.nio.charset.StandardCharsets;

/**
 * Responsavel por difundir avisos de licitacoes aceites, fechos e cancelamentos
 * para o grupo multicast UDP configurado (requisitos I1, I3, C1 e C2).
 *
 * <p>Formato dos avisos (UTF-8, uma linha de pares {@code chave=valor}):</p>
 * <ul>
 *   <li>{@code AVISO id=<id> seq=<seq> tipo=LICITACAO valor=<val> licitador=<user> restante=<seg> adiado=<true|false>}</li>
 *   <li>{@code AVISO id=<id> seq=<seq> tipo=FECHO melhor=<val> vencedor=<user|-> licitacoes=<n>}</li>
 *   <li>{@code AVISO id=<id> seq=<seq> tipo=CANCELADO melhor=<val> vencedor=- licitacoes=<n>}</li>
 * </ul>
 *
 * @author Diogo Costa (8240696)
 * @author Jose Costa (8240748)
 */
public class DifusorMulticast implements AutoCloseable {
    private final InetAddress grupo;
    private final int porto;
    private final MulticastSocket socket;

    /**
     * Inicializa o difusor multicast para o endereco de grupo e porto UDP indicados (TTL = 1).
     *
     * @param enderecoGrupo endereco IP do grupo multicast (ex.: {@code 239.255.0.1})
     * @param porto porto UDP de destino
     * @throws IOException se nao for possivel resolver o endereco ou abrir o {@link MulticastSocket}
     */
    public DifusorMulticast(String enderecoGrupo, int porto) throws IOException {
        this.grupo = InetAddress.getByName(enderecoGrupo);
        this.porto = porto;
        this.socket = new MulticastSocket();
        this.socket.setTimeToLive(1);
    }

    /**
     * Difunde um aviso de licitacao aceite, indicando tambem se houve prolongamento anti-sniping.
     *
     * @param id identificador do leilao
     * @param seq numero de sequencia do aviso no leilao
     * @param valor valor da licitacao aceite
     * @param licitador nome do utilizador autor da licitacao
     * @param restanteSeg segundos restantes ate ao fecho (ja atualizados se houve anti-sniping)
     * @param adiado {@code true} se o fecho foi adiado por anti-sniping
     */
    public void enviarLicitacao(int id, int seq, int valor, String licitador, long restanteSeg, boolean adiado) {
        String msg = "AVISO id=" + id
                + " seq=" + seq
                + " tipo=LICITACAO"
                + " valor=" + valor
                + " licitador=" + licitador
                + " restante=" + restanteSeg
                + " adiado=" + adiado;
        enviar(msg);
    }

    /**
     * Difunde um aviso de fecho automatico do leilao por expiracao do tempo.
     *
     * @param id identificador do leilao
     * @param seq numero de sequencia do aviso no leilao
     * @param melhor melhor valor atingido ({@code 0} sem licitacoes)
     * @param vencedor nome do vencedor ou {@code "-"} se nao houve licitacoes
     * @param licitacoes numero total de licitacoes aceites
     */
    public void enviarFecho(int id, int seq, int melhor, String vencedor, int licitacoes) {
        String msg = "AVISO id=" + id
                + " seq=" + seq
                + " tipo=FECHO"
                + " melhor=" + melhor
                + " vencedor=" + vencedor
                + " licitacoes=" + licitacoes;
        enviar(msg);
    }

    /**
     * Difunde um aviso de cancelamento administrativo do leilao via RMI (sem vencedor).
     *
     * @param id identificador do leilao cancelado
     * @param seq numero de sequencia do aviso no leilao
     * @param melhor melhor valor registado antes do cancelamento
     * @param licitacoes numero de licitacoes aceites antes do cancelamento
     */
    public void enviarCancelamento(int id, int seq, int melhor, int licitacoes) {
        String msg = "AVISO id=" + id
                + " seq=" + seq
                + " tipo=CANCELADO"
                + " melhor=" + melhor
                + " vencedor=-"
                + " licitacoes=" + licitacoes;
        enviar(msg);
    }

    /**
     * Codifica a mensagem em UTF-8 e envia-a como datagrama UDP para o grupo multicast.
     *
     * @param mensagem texto completo do aviso a difundir
     */
    private synchronized void enviar(String mensagem) {
        byte[] dados = mensagem.getBytes(StandardCharsets.UTF_8);
        DatagramPacket pacote = new DatagramPacket(dados, dados.length, grupo, porto);
        try {
            socket.send(pacote);
        } catch (IOException e) {
            System.err.println("[MULTICAST] Erro ao enviar aviso: " + e.getMessage());
        }
    }

    /**
     * Fecha o socket multicast associado a este difusor.
     */
    @Override
    public void close() {
        socket.close();
    }
}

