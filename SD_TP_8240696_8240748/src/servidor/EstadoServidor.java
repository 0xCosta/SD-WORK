package servidor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Estado partilhado central do servidor e ponto unico de sincronizacao (regiao critica).
 *
 * <p>Todos os metodos que leem ou alteram utilizadores, leiloes ou sessoes ativas sao
 * {@code synchronized} no monitor desta instancia. Tanto as threads TCP ({@link AtendedorCliente}),
 * como as threads Java RMI ({@code ConsolaAdmin}) e o temporizador de fecho (I3) competem
 * pelo mesmo lock, garantindo atomicidade estrita entre licitacoes simultaneas (B5),
 * cancelamentos RMI (C1) e fechos pelo relogio do servidor (B6/I3/C2).</p>
 *
 * @author Diogo Costa (8240696)
 * @author Jose Costa (8240748)
 */
public class EstadoServidor {
    private final Map<String, String> utilizadores = new HashMap<>();
    private final Map<Integer, Leilao> leiloes = new TreeMap<>();
    private final Map<String, Integer> sessoesAtivas = new TreeMap<>();
    private int proximoId = 1;

    private final Historico historico;
    private final DifusorMulticast difusor;
    private final int antiSnipingSeg;

    /**
     * Constroi o estado central do servidor.
     *
     * @param historico gestor de persistencia WAL em ficheiro
     * @param difusor difusor de avisos UDP multicast (pode ser {@code null} em testes isolados)
     * @param antiSnipingSeg janela de anti-sniping em segundos ({@code 0} desativa o adiamento)
     */
    public EstadoServidor(Historico historico, DifusorMulticast difusor, int antiSnipingSeg) {
        this.historico = historico;
        this.difusor = difusor;
        this.antiSnipingSeg = Math.max(0, antiSnipingSeg);
    }

    /**
     * Calcula o resumo SHA-256 em hexadecimal minusculo (requisito B3).
     * A palavra-passe nunca e guardada nem escrita em claro.
     *
     * @param texto texto de entrada (palavra-passe em claro)
     * @return resumo SHA-256 com 64 caracteres hexadecimais minusculos
     */
    public static String sha256(String texto) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(texto.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Algoritmo SHA-256 indisponivel", e);
        }
    }

    // --- Metodos de reconstrucao do historico no arranque ---

    /**
     * Repoe um registo de utilizador lido do historico no arranque.
     *
     * @param user nome do utilizador
     * @param hashSha256 resumo SHA-256 hexadecimal de 64 caracteres
     */
    synchronized void aplicarRegistoHistorico(String user, String hashSha256) {
        if (user == null || user.isEmpty() || hashSha256 == null || hashSha256.length() != 64) {
            throw new IllegalArgumentException("Registo USER invalido no historico");
        }
        utilizadores.put(user, hashSha256);
    }

    /**
     * Repoe um leilao criado lido do historico no arranque, atualizando {@code proximoId}.
     *
     * @param id identificador do leilao
     * @param criador utilizador criador
     * @param base preco base
     * @param incremento incremento minimo
     * @param horaFechoMillis hora de fecho em milissegundos
     * @param artigo descricao do artigo
     */
    synchronized void aplicarCriacaoHistorico(int id, String criador, int base, int incremento, long horaFechoMillis, String artigo) {
        if (id <= 0 || base < 0 || incremento <= 0 || artigo.isEmpty()) {
            throw new IllegalArgumentException("Registo CRIAR invalido no historico");
        }
        Leilao l = new Leilao(id, artigo, base, incremento, criador, horaFechoMillis);
        leiloes.put(id, l);
        if (id >= proximoId) {
            proximoId = id + 1;
        }
    }

    /**
     * Repoe uma licitacao aceite lida do historico no arranque, incluindo eventual adiamento anti-sniping.
     *
     * @param id identificador do leilao
     * @param licitador utilizador autor da licitacao
     * @param valor valor da licitacao
     * @param numOrdem numero de ordem da licitacao no leilao
     * @param novaHoraFechoMillis hora de fecho apos a licitacao
     * @param seqAviso numero de sequencia do aviso multicast
     */
    synchronized void aplicarLicitacaoHistorico(int id, String licitador, int valor, int numOrdem, long novaHoraFechoMillis, int seqAviso) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            throw new IllegalArgumentException("Registo LICITAR para leilao inexistente: " + id);
        }
        l.licitacoes = numOrdem;
        l.melhor = valor;
        l.vencedor = licitador;
        l.horaFechoMillis = novaHoraFechoMillis;
        l.sequenciaAviso = seqAviso;
    }

    /**
     * Repoe o fecho de um leilao lido do historico no arranque.
     *
     * @param id identificador do leilao
     * @param vencedor nome do vencedor ou {@code "-"}
     * @param seqAviso numero de sequencia do aviso de fecho
     */
    synchronized void aplicarFechoHistorico(int id, String vencedor, int seqAviso) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            throw new IllegalArgumentException("Registo FECHAR para leilao inexistente: " + id);
        }
        l.fechado = true;
        l.vencedor = vencedor;
        l.sequenciaAviso = seqAviso;
    }

    /**
     * Repoe o cancelamento administrativo de um leilao lido do historico no arranque.
     *
     * @param id identificador do leilao cancelado
     * @param seqAviso numero de sequencia do aviso de cancelamento
     */
    synchronized void aplicarCancelamentoHistorico(int id, int seqAviso) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            throw new IllegalArgumentException("Registo CANCELAR para leilao inexistente: " + id);
        }
        l.fechado = true;
        l.cancelado = true;
        l.vencedor = "-";
        l.sequenciaAviso = seqAviso;
    }

    // --- Operacoes do protocolo TCP (chamadas por AtendedorCliente) ---

    /**
     * Regista um novo utilizador no sistema, gravando apenas o resumo SHA-256 no historico.
     *
     * @param user nome de utilizador validado
     * @param password palavra-passe em claro (convertida de imediato para SHA-256)
     * @return {@code "OK"} ou mensagem {@code "ERRO EXISTE ..."} / {@code "ERRO INTERNO ..."}
     */
    public synchronized String registar(String user, String password) {
        if (utilizadores.containsKey(user)) {
            return "ERRO EXISTE utilizador ja registado";
        }
        String hash = sha256(password);
        try {
            historico.registarUtilizador(user, hash);
        } catch (IOException e) {
            return "ERRO INTERNO falha ao gravar registo";
        }
        utilizadores.put(user, hash);
        return "OK";
    }

    /**
     * Autentica um utilizador e incrementa a contagem de sessoes ativas desse utilizador.
     *
     * @param user nome de utilizador
     * @param password palavra-passe fornecida
     * @return {@code "OK"} ou {@code "ERRO CREDENCIAIS ..."}
     */
    public synchronized String login(String user, String password) {
        String hashEsperado = utilizadores.get(user);
        if (hashEsperado == null || !hashEsperado.equals(sha256(password))) {
            return "ERRO CREDENCIAIS utilizador ou palavra-passe invalidos";
        }
        sessoesAtivas.merge(user, 1, Integer::sum);
        return "OK";
    }

    /**
     * Encerra uma sessao ativa do utilizador indicado (chamado em SAIR ou desconexao TCP).
     *
     * @param user nome do utilizador cuja sessao terminou (ignorado se {@code null})
     */
    public synchronized void terminarSessao(String user) {
        if (user == null) {
            return;
        }
        sessoesAtivas.computeIfPresent(user, (k, v) -> v > 1 ? v - 1 : null);
    }

    /**
     * Cria um novo leilao, persiste-o no historico e atribui-lhe um identificador sequencial.
     *
     * @param criador utilizador autenticado criador do leilao
     * @param base preco base minimo
     * @param incremento incremento minimo entre licitacoes
     * @param duracaoSeg duracao em segundos a partir do relogio do servidor
     * @param artigo descricao do artigo
     * @return {@code "OK id=<id>"} ou {@code "ERRO INTERNO ..."}
     */
    public synchronized String criarLeilao(String criador, int base, int incremento, int duracaoSeg, String artigo) {
        int id = proximoId;
        long agora = System.currentTimeMillis();
        long horaFecho = agora + duracaoSeg * 1000L;
        try {
            historico.registarCriacao(id, criador, base, incremento, horaFecho, artigo);
        } catch (IOException e) {
            return "ERRO INTERNO falha ao gravar leilao";
        }
        Leilao l = new Leilao(id, artigo, base, incremento, criador, horaFecho);
        leiloes.put(id, l);
        proximoId++;
        return "OK id=" + id;
    }

    /**
     * Lista todos os leiloes por ordem crescente de id, fechando previamente os que ja expiraram.
     *
     * @return lista de linhas no formato do Anexo A ({@code "OK <n>"} seguida de {@code n} linhas {@code "LEILAO ..."})
     */
    public synchronized List<String> listar() {
        long agora = System.currentTimeMillis();
        fecharTodosExpirados(agora);

        List<String> resposta = new ArrayList<>(leiloes.size() + 1);
        resposta.add("OK " + leiloes.size());
        for (Leilao l : leiloes.values()) {
            resposta.add("LEILAO " + l.formatarRegisto(agora));
        }
        return resposta;
    }

    /**
     * Consulta o estado atual de um leilao pelo formato exato do Anexo A.
     *
     * @param id identificador do leilao
     * @return {@code "OK <registo>"} ou {@code "ERRO INEXISTENTE ..."}
     */
    public synchronized String consultar(int id) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            return "ERRO INEXISTENTE leilao nao existe";
        }
        long agora = System.currentTimeMillis();
        fecharSeExpirado(l, agora);
        return "OK " + l.formatarRegisto(agora);
    }

    /**
     * Extensao ao protocolo (comando {@code ESTADO <id>}) para recuperacao de perdas UDP via TCP (I2).
     *
     * @param id identificador do leilao
     * @return {@code "OK seq=<seq> cancelado=<bool> <registo>"} ou {@code "ERRO INEXISTENTE ..."}
     */
    public synchronized String estadoEstendido(int id) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            return "ERRO INEXISTENTE leilao nao existe";
        }
        long agora = System.currentTimeMillis();
        fecharSeExpirado(l, agora);
        return "OK seq=" + l.sequenciaAviso + " cancelado=" + l.cancelado + " " + l.formatarRegisto(agora);
    }

    /**
     * Processa uma licitacao de forma atomica: valida regras do Anexo A, aplica anti-sniping (C2),
     * persiste no historico antes de responder OK (B7) e difunde aviso UDP multicast (I1).
     *
     * @param licitador utilizador autenticado que efetua a licitacao
     * @param id identificador do leilao
     * @param valor valor proposto
     * @return {@code "OK n=<k>"} ou erro ({@code INEXISTENTE}, {@code FECHADO}, {@code PROPRIO}, {@code BAIXA}, {@code INTERNO})
     */
    public synchronized String licitar(String licitador, int id, int valor) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            return "ERRO INEXISTENTE leilao nao existe";
        }

        long agora = System.currentTimeMillis();
        fecharSeExpirado(l, agora);

        if (l.fechado || agora >= l.horaFechoMillis) {
            return "ERRO FECHADO leilao ja fechou";
        }
        if (l.criador.equals(licitador)) {
            return "ERRO PROPRIO o criador nao pode licitar no seu leilao";
        }

        long minimo = (l.licitacoes == 0)
                ? (long) l.base
                : (long) l.melhor + (long) l.incremento;
        if (valor < minimo) {
            return "ERRO BAIXA valor inferior ao minimo";
        }

        int novoNumOrdem = l.licitacoes + 1;
        int novoSeq = l.sequenciaAviso + 1;
        long novaHoraFecho = l.horaFechoMillis;
        boolean adiado = false;

        if (antiSnipingSeg > 0) {
            long restanteAntesMillis = l.horaFechoMillis - agora;
            long janelaMillis = antiSnipingSeg * 1000L;
            if (restanteAntesMillis <= janelaMillis) {
                novaHoraFecho = agora + janelaMillis;
                adiado = true;
            }
        }

        try {
            historico.registarLicitacao(id, licitador, valor, novoNumOrdem, novaHoraFecho, novoSeq);
        } catch (IOException e) {
            return "ERRO INTERNO falha ao gravar licitacao";
        }

        l.licitacoes = novoNumOrdem;
        l.melhor = valor;
        l.vencedor = licitador;
        l.horaFechoMillis = novaHoraFecho;
        l.sequenciaAviso = novoSeq;

        if (difusor != null) {
            long restanteSeg = l.calcularRestanteSeg(agora);
            difusor.enviarLicitacao(id, novoSeq, valor, licitador, restanteSeg, adiado);
        }

        return "OK n=" + novoNumOrdem;
    }

    // --- Fecho automatico pelo relogio do servidor (I3 e I4) ---

    /**
     * Fecha todos os leiloes cuja hora de fecho ja foi atingida pelo relogio do servidor,
     * gravando cada fecho no historico e emitindo o aviso multicast respetivo (I3 e I4).
     *
     * @return numero de leiloes fechados nesta verificacao
     */
    public synchronized int fecharLeiloesVencidos() {
        return fecharTodosExpirados(System.currentTimeMillis());
    }

    /**
     * Percorre todos os leiloes e fecha os que atingiram ou ultrapassaram a hora de fecho.
     *
     * @param agora instante atual do relogio do servidor em milissegundos
     * @return numero de leiloes fechados
     */
    private int fecharTodosExpirados(long agora) {
        int fechados = 0;
        for (Leilao l : leiloes.values()) {
            if (fecharSeExpirado(l, agora)) {
                fechados++;
            }
        }
        return fechados;
    }

    /**
     * Fecha um leilao individual se estiver aberto e a sua hora de fecho ja tiver sido atingida,
     * gravando o evento no historico e emitindo o aviso multicast {@code tipo=FECHO}.
     *
     * @param l leilao a verificar
     * @param agora instante atual do relogio do servidor em milissegundos
     * @return {@code true} se o leilao foi fechado nesta chamada; {@code false} caso contrario
     */
    private boolean fecharSeExpirado(Leilao l, long agora) {
        if (l.fechado || agora < l.horaFechoMillis) {
            return false;
        }
        int novoSeq = l.sequenciaAviso + 1;
        try {
            historico.registarFecho(l.id, l.vencedor, novoSeq);
        } catch (IOException e) {
            System.err.println("[ERRO] Falha ao gravar fecho do leilao #" + l.id + ": " + e.getMessage());
            return false;
        }
        l.fechado = true;
        l.sequenciaAviso = novoSeq;

        if (difusor != null) {
            difusor.enviarFecho(l.id, novoSeq, l.melhor, l.vencedor, l.licitacoes);
        }
        return true;
    }

    // --- Operacoes de administracao via Java RMI (C1) ---

    /**
     * Operacao RMI que lista todos os leiloes com o respetivo numero de sequencia e estado de cancelamento.
     *
     * @return lista ordenada de leiloes formatados para a consola de administracao
     */
    public synchronized List<String> adminListarLeiloes() {
        long agora = System.currentTimeMillis();
        fecharTodosExpirados(agora);

        List<String> lista = new ArrayList<>(leiloes.size());
        for (Leilao l : leiloes.values()) {
            lista.add(l.formatarRegisto(agora) + " seq=" + l.sequenciaAviso + " cancelado=" + l.cancelado);
        }
        return lista;
    }

    /**
     * Operacao RMI que devolve os utilizadores com pelo menos uma sessao TCP iniciada.
     *
     * @return lista ordenada de nomes de utilizadores online
     */
    public synchronized List<String> adminListarUtilizadoresOnline() {
        return new ArrayList<>(sessoesAtivas.keySet());
    }

    /**
     * Operacao RMI que cancela atomicamente um leilao aberto, removendo vencedor,
     * persistindo o cancelamento no historico e difundindo aviso multicast {@code tipo=CANCELADO}.
     *
     * @param id identificador do leilao a cancelar
     * @return {@code "OK ..."} em caso de sucesso ou {@code "ERRO ..."} se inexistente, fechado ou erro de I/O
     */
    public synchronized String adminCancelarLeilao(int id) {
        Leilao l = leiloes.get(id);
        if (l == null) {
            return "ERRO INEXISTENTE leilao " + id + " nao existe";
        }
        long agora = System.currentTimeMillis();
        fecharSeExpirado(l, agora);
        if (l.fechado) {
            return "ERRO FECHADO leilao " + id + " ja esta fechado";
        }

        int novoSeq = l.sequenciaAviso + 1;
        try {
            historico.registarCancelamento(id, novoSeq);
        } catch (IOException e) {
            return "ERRO INTERNO falha ao gravar cancelamento";
        }

        l.fechado = true;
        l.cancelado = true;
        l.vencedor = "-";
        l.sequenciaAviso = novoSeq;

        if (difusor != null) {
            difusor.enviarCancelamento(id, novoSeq, l.melhor, l.licitacoes);
        }
        return "OK leilao " + id + " cancelado (seq=" + novoSeq + ")";
    }
}

