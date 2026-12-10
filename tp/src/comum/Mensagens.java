package comum;

import java.util.HashMap;
import java.util.Map;

/**
 * Utilitarios de parsing de mensagens chave=valor partilhados entre o Cliente
 * e as ferramentas de demonstracao.
 *
 * @author Diogo Costa (8240696)
 * @author Jose Costa (8240748)
 */
public final class Mensagens {
    private Mensagens() {
    }

    /**
     * Faz parsing de pares {@code chave=valor} separados por espaco, preservando
     * o campo {@code artigo=...} ate ao fim da linha (podendo conter espacos).
     *
     * @param texto linha de pares chave=valor a analisar
     * @return mapa com as chaves e respetivos valores extraidos
     */
    public static Map<String, String> parseChaveValor(String texto) {
        Map<String, String> m = new HashMap<>();
        int i = 0;
        int n = texto.length();
        while (i < n) {
            while (i < n && texto.charAt(i) == ' ') {
                i++;
            }
            if (i >= n) {
                break;
            }
            int eq = texto.indexOf('=', i);
            if (eq < 0) {
                break;
            }
            String chave = texto.substring(i, eq);
            if ("artigo".equals(chave)) {
                m.put(chave, texto.substring(eq + 1));
                break;
            }
            int sp = texto.indexOf(' ', eq + 1);
            if (sp < 0) {
                m.put(chave, texto.substring(eq + 1));
                break;
            }
            m.put(chave, texto.substring(eq + 1, sp));
            i = sp + 1;
        }
        return m;
    }
}

