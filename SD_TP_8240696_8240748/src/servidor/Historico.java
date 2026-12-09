package servidor;

import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Gestor de persistencia em ficheiro de texto UTF-8 (Write-Ahead Log, requisito B7).
 *
 * <p>Formato das linhas (campos separados por {@code '\t'}, terminados por {@code "\tEND\n"}):</p>
 * <ul>
 *   <li>{@code USER\t<utilizador>\t<sha256>\tEND}</li>
 *   <li>{@code CRIAR\t<id>\t<criador>\t<base>\t<incremento>\t<horaFechoMillis>\t<artigo>\tEND}</li>
 *   <li>{@code LICITAR\t<id>\t<licitador>\t<valor>\t<numOrdem>\t<novaHoraFechoMillis>\t<seqAviso>\tEND}</li>
 *   <li>{@code FECHAR\t<id>\t<vencedor>\t<seqAviso>\tEND}</li>
 *   <li>{@code CANCELAR\t<id>\t<seqAviso>\tEND}</li>
 * </ul>
 *
 * @author Diogo Costa (8240696)
 * @author Jose Costa (8240748)
 */
public class Historico implements AutoCloseable {
    private final Path ficheiro;
    private FileOutputStream out;

    /**
     * Cria um gestor de historico associado ao caminho de ficheiro indicado.
     *
     * @param ficheiro caminho do ficheiro de historico WAL
     */
    public Historico(Path ficheiro) {
        this.ficheiro = ficheiro;
    }

    /**
     * Carrega o historico existente para repor o estado em memoria e abre o ficheiro em modo append.
     * Se a ultima linha estiver truncada (por queda durante a gravacao), ignora-a
     * e trunca o ficheiro ate ao ultimo registo valido para nao corromper escritas futuras.
     *
     * @param estado instancia de {@link EstadoServidor} a reconstruir
     * @throws IOException em caso de erro de leitura/escrita ou corrupcao no meio do ficheiro
     */
    public synchronized void carregarEAbrir(EstadoServidor estado) throws IOException {
        Path pai = ficheiro.toAbsolutePath().getParent();
        if (pai != null) {
            Files.createDirectories(pai);
        }

        if (Files.exists(ficheiro)) {
            byte[] dados = Files.readAllBytes(ficheiro);
            long ultimoOffsetValido = 0;
            int pos = 0;
            int linhaNum = 0;
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);

            while (pos < dados.length) {
                linhaNum++;
                int inicioLinha = pos;
                boolean viuNewline = false;
                while (pos < dados.length) {
                    if (dados[pos] == '\n') {
                        viuNewline = true;
                        pos++;
                        break;
                    }
                    pos++;
                }

                boolean ehUltimaLinha = (pos == dados.length);
                int fimConteudo = viuNewline ? (pos - 1) : pos;
                if (fimConteudo > inicioLinha && dados[fimConteudo - 1] == '\r') {
                    fimConteudo--;
                }

                if (fimConteudo == inicioLinha) {
                    if (viuNewline) {
                        ultimoOffsetValido = pos;
                    }
                    continue;
                }

                boolean valida = false;
                if (viuNewline) {
                    try {
                        String linha = decoder.decode(ByteBuffer.wrap(dados, inicioLinha, fimConteudo - inicioLinha)).toString();
                        decoder.reset();
                        valida = processarLinhaHistorico(linha, estado);
                    } catch (CharacterCodingException | IllegalArgumentException e) {
                        valida = false;
                    }
                }

                if (!valida) {
                    if (ehUltimaLinha) {
                        System.err.println("[HISTORICO] Ultima linha truncada ou invalida na linha "
                                + linhaNum + " — ignorada no arranque.");
                        try (FileChannel ch = FileChannel.open(ficheiro, StandardOpenOption.WRITE)) {
                            ch.truncate(ultimoOffsetValido);
                        }
                        break;
                    } else {
                        throw new IOException("Registo corrompido no meio do historico na linha " + linhaNum);
                    }
                }

                ultimoOffsetValido = pos;
            }
        }

        this.out = new FileOutputStream(ficheiro.toFile(), true);
    }

    /**
     * Faz parsing de uma linha completa do historico WAL e aplica o respetivo evento ao estado.
     *
     * @param linha linha descodificada em UTF-8 (sem {@code \r} nem {@code \n})
     * @param estado instancia de {@link EstadoServidor} onde aplicar o evento
     * @return {@code true} se a linha for valida e aplicada; {@code false} se estiver mal formada
     */
    private boolean processarLinhaHistorico(String linha, EstadoServidor estado) {
        String[] p = linha.split("\t", -1);
        if (p.length < 2 || !"END".equals(p[p.length - 1])) {
            return false;
        }
        switch (p[0]) {
            case "USER":
                if (p.length != 4) {
                    return false;
                }
                estado.aplicarRegistoHistorico(p[1], p[2]);
                return true;
            case "CRIAR":
                if (p.length != 8) {
                    return false;
                }
                estado.aplicarCriacaoHistorico(
                        Integer.parseInt(p[1]),
                        p[2],
                        Integer.parseInt(p[3]),
                        Integer.parseInt(p[4]),
                        Long.parseLong(p[5]),
                        p[6]
                );
                return true;
            case "LICITAR":
                if (p.length != 8) {
                    return false;
                }
                estado.aplicarLicitacaoHistorico(
                        Integer.parseInt(p[1]),
                        p[2],
                        Integer.parseInt(p[3]),
                        Integer.parseInt(p[4]),
                        Long.parseLong(p[5]),
                        Integer.parseInt(p[6])
                );
                return true;
            case "FECHAR":
                if (p.length != 5) {
                    return false;
                }
                estado.aplicarFechoHistorico(
                        Integer.parseInt(p[1]),
                        p[2],
                        Integer.parseInt(p[3])
                );
                return true;
            case "CANCELAR":
                if (p.length != 4) {
                    return false;
                }
                estado.aplicarCancelamentoHistorico(
                        Integer.parseInt(p[1]),
                        Integer.parseInt(p[2])
                );
                return true;
            default:
                return false;
        }
    }

    /**
     * Serializa os campos separados por tabulacao com a sentinela final {@code \tEND\n},
     * escrevendo e fazendo flush imediato no ficheiro de historico.
     *
     * @param campos sequencia de campos que compoem o registo WAL
     * @throws IOException se o ficheiro nao estiver aberto ou ocorrer erro de escrita
     */
    private synchronized void escreverRegisto(String... campos) throws IOException {
        if (out == null) {
            throw new IOException("Historico nao esta aberto para escrita");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        for (int i = 0; i < campos.length; i++) {
            if (i > 0) {
                baos.write('\t');
            }
            baos.write(campos[i].getBytes(StandardCharsets.UTF_8));
        }
        baos.write('\t');
        baos.write('E');
        baos.write('N');
        baos.write('D');
        baos.write('\n');

        out.write(baos.toByteArray());
        out.flush();
    }

    /**
     * Persiste o registo de um novo utilizador com o respetivo resumo SHA-256.
     *
     * @param user nome de utilizador
     * @param sha256 resumo hexadecimal SHA-256 da palavra-passe
     * @throws IOException em caso de falha de escrita no ficheiro
     */
    public void registarUtilizador(String user, String sha256) throws IOException {
        escreverRegisto("USER", user, sha256);
    }

    /**
     * Persiste a criacao de um novo leilao.
     *
     * @param id identificador unico do leilao
     * @param criador utilizador criador do leilao
     * @param base preco base minimo
     * @param incremento incremento minimo de licitacao
     * @param horaFechoMillis instante de fecho em milissegundos (relogio do servidor)
     * @param artigo descricao do artigo
     * @throws IOException em caso de falha de escrita no ficheiro
     */
    public void registarCriacao(int id, String criador, int base, int incremento, long horaFechoMillis, String artigo) throws IOException {
        escreverRegisto("CRIAR",
                Integer.toString(id),
                criador,
                Integer.toString(base),
                Integer.toString(incremento),
                Long.toString(horaFechoMillis),
                artigo);
    }

    /**
     * Persiste uma licitacao aceite (antes de o servidor responder OK ao cliente).
     *
     * @param id identificador do leilao
     * @param licitador utilizador autor da licitacao
     * @param valor valor licitado
     * @param numOrdem numero de ordem da licitacao no leilao
     * @param novaHoraFechoMillis hora de fecho atualizada (inclui eventual anti-sniping)
     * @param seqAviso numero de sequencia do aviso multicast correspondente
     * @throws IOException em caso de falha de escrita no ficheiro
     */
    public void registarLicitacao(int id, String licitador, int valor, int numOrdem, long novaHoraFechoMillis, int seqAviso) throws IOException {
        escreverRegisto("LICITAR",
                Integer.toString(id),
                licitador,
                Integer.toString(valor),
                Integer.toString(numOrdem),
                Long.toString(novaHoraFechoMillis),
                Integer.toString(seqAviso));
    }

    /**
     * Persiste o fecho automatico de um leilao por expiracao do tempo.
     *
     * @param id identificador do leilao
     * @param vencedor utilizador vencedor ou {@code "-"} se nao houve licitacoes
     * @param seqAviso numero de sequencia do aviso multicast de fecho
     * @throws IOException em caso de falha de escrita no ficheiro
     */
    public void registarFecho(int id, String vencedor, int seqAviso) throws IOException {
        escreverRegisto("FECHAR",
                Integer.toString(id),
                vencedor,
                Integer.toString(seqAviso));
    }

    /**
     * Persiste o cancelamento administrativo de um leilao via Java RMI.
     *
     * @param id identificador do leilao cancelado
     * @param seqAviso numero de sequencia do aviso multicast de cancelamento
     * @throws IOException em caso de falha de escrita no ficheiro
     */
    public void registarCancelamento(int id, int seqAviso) throws IOException {
        escreverRegisto("CANCELAR",
                Integer.toString(id),
                Integer.toString(seqAviso));
    }

    /**
     * Faz flush e fecha o fluxo de escrita do ficheiro de historico.
     *
     * @throws IOException em caso de erro ao encerrar o ficheiro
     */
    @Override
    public synchronized void close() throws IOException {
        if (out != null) {
            out.flush();
            out.close();
            out = null;
        }
    }
}

