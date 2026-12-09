package comum;

import java.rmi.Remote;
import java.rmi.RemoteException;
import java.util.List;

/**
 * Interface remota Java RMI para a Consola de Administracao (requisito C1).
 * A consola corre num processo separado e nao guarda estado proprio,
 * delegando todas as consultas e operacoes no servidor.
 *
 * @author Diogo Costa (8240696)
 * @author Jose Costa (8240748)
 */
public interface AdminRMI extends Remote {

    /**
     * Lista todos os leiloes existentes no servidor, por ordem crescente de identificador.
     *
     * @return lista de registos formatados no formato do Anexo A seguidos de {@code seq} e {@code cancelado}
     * @throws RemoteException em caso de falha de comunicacao RMI
     */
    List<String> listarLeiloes() throws RemoteException;

    /**
     * Lista os utilizadores com pelo menos uma sessao TCP autenticada ativa neste momento.
     *
     * @return lista ordenada de nomes de utilizadores com sessao ativa
     * @throws RemoteException em caso de falha de comunicacao RMI
     */
    List<String> listarUtilizadoresOnline() throws RemoteException;

    /**
     * Cancela um leilao aberto, encerrando-o sem vencedor, gravando o evento no historico
     * e difundindo o respetivo aviso UDP multicast.
     *
     * @param id identificador unico do leilao a cancelar
     * @return {@code "OK ..."} em caso de sucesso ou {@code "ERRO <CODIGO> <motivo>"} caso contrario
     * @throws RemoteException em caso de falha de comunicacao RMI
     */
    String cancelarLeilao(int id) throws RemoteException;
}

