# LEI/LSIRC · Sistemas Distribuídos — Trabalho Prático (2026/2027)

## Leilões em Tempo Real

| Campo | Informação |
| :--- | :--- |
| **Unidade curricular** | Sistemas Distribuídos (LEI + LSIRC), 2026/2027 |
| **Docente** | Ricardo Costa — `rcosta@estg.ipp.pt` |
| **Grupo** | Diogo Costa (`8240696`) e José Costa (`8240748`) |
| **Nível declarado** | **Nível Completo** (`B1–B7`, `I1–I4`, `C1–C2`) |
| **Início** | Semana de 09/11/2026 |
| **Entrega** | 11/12/2026, no Moodle (`8240696-8240748.zip`) |
| **Defesas** | 14 a 18/12/2026 |

> **Instruções de compilação, arranque e cenários de demonstração:** consultar [`tp/README.md`](tp/README.md).

---

## 1. Descrição

Construir um **sistema distribuído de leilões em tempo real**. Um servidor guarda os leilões; vários clientes de consola, em processos diferentes, registam-se, criam leilões, licitam e acompanham o que se passa. Cada licitação aceite é difundida a quem acompanha o leilão e, no fecho, o vencedor é anunciado a todos.

O sistema trata cinco problemas fundamentais de sistemas distribuídos, verificáveis em execução:
- **Concorrência:** clientes a alterar o mesmo leilão ao mesmo tempo;
- **Protocolo:** mensagens e sequências acordadas entre processos;
- **Difusão:** um aviso, muitos destinatários, tolerância a avisos perdidos;
- **Tempo:** decisão de fecho baseada exclusivamente no relógio do servidor;
- **Falhas:** recuperação após reinício ou queda do servidor.

Exemplo de troca (protocolo base do Anexo A):
```text
ana> LOGIN ana segredo1
srv> OK
ana> CRIAR 100 5 300 Relógio de bolso     (base, incremento, duração em s)
srv> OK id=1
rui> LICITAR 1 105                        (o rui já fez LOGIN)
srv> OK n=1                               (aceite: 1.ª licitação do leilão 1)
rui> LICITAR 1 106
srv> ERRO BAIXA valor inferior ao minimo
multicast -> aviso: leilão 1, n.º 1, valor 105, rui
```

---

## 2. Definições (Válidas para Todos os Níveis)

- **Leilão:** identificador, artigo, preço base, incremento mínimo, criador e hora de fecho. Preços e licitações são valores inteiros; o incremento é positivo. O cliente indica a duração; a hora de fecho é calculada pelo **relógio do servidor**, o único usado para decidir se o leilão está aberto (`hora do servidor < hora de fecho`). No Nível Completo, a hora de fecho pode ser adiada (`C2`) e o leilão pode ser cancelado (`C1`).
- **Licitação válida:** pedida por um utilizador autenticado que **não é o criador**, num leilão existente e aberto, com valor não inferior ao preço base (sem licitações) ou ao melhor valor mais o incremento (caso contrário). O vencedor atual pode voltar a licitar.
- **Aceite:** licitação válida no instante em que o servidor a processa. Recebe um número de ordem no leilão (`1, 2, 3, ...`) e fica **gravada no histórico antes de o servidor responder `OK`**. Uma licitação inválida é rejeitada com erro e motivo e não altera nada.
- **Concorrentes:** duas licitações simultâneas no mesmo leilão são processadas uma a seguir à outra por alguma ordem: nenhuma se perde, nenhuma se sobrepõe e a segunda é avaliada contra o estado deixado pela primeira.
- **Vencedor:** autor da última licitação aceite; sem licitações, o leilão fecha sem vencedor. Um leilão cancelado também não tem vencedor.
- **Aviso:** datagrama multicast contendo pelo menos o leilão e o **número de sequência por leilão** (`1, 2, 3, ...` — um por licitação aceite, fecho ou cancelamento). Há perda quando o cliente recebe um aviso com número superior ao último visto mais um.
- **Cancelado (Nível Completo):** leilão aberto fechado pela consola de administração antes da hora, sem vencedor. Conta como fecho; no Anexo A aparece `FECHADO` com `vencedor=-` e `restante=0`.

---

## 3. Níveis e Requisitos

Cada nível inclui os anteriores: **Base** até ~12, **Intermédio** até ~16, **Completo** até 20.

### Nível Base
- **B1** Servidor TCP concorrente (uma *thread* por cliente ou *pool* sem bloqueio, ex. `newCachedThreadPool`), porto configurável (`5050` por omissão).
- **B2** Protocolo do Anexo A cumprido à letra; extensões documentadas no relatório sem alterar os comandos do anexo; mensagens inválidas devolvem `ERRO` sem derrubar o servidor; validado com `Conformidade.java`.
- **B3** Registo e login (`REGISTAR` e `LOGIN`). A palavra-passe nunca aparece em claro: guarda-se apenas o resumo `SHA-256` (`MessageDigest`). Sem login só se pode registar, listar, consultar e sair.
- **B4** Criar, listar, consultar e licitar leilões (`CRIAR`, `LISTAR`, `CONSULTAR`, `LICITAR`) com o formato exato do Anexo A.
- **B5** Licitação atómica: licitações simultâneas no mesmo leilão nunca se perdem nem se sobrepõem.
- **B6** Licitação a um leilão fechado (hora do servidor $\ge$ hora de fecho) é rejeitada.
- **B7** Histórico persistente em ficheiro (sem base de dados): registos com `SHA-256`, leilões criados, licitações aceites (gravadas **antes** de responder `OK`) e fechos. No arranque repõe o estado; uma última linha truncada não impede o arranque.

### Nível Intermédio
- **I1** Cada licitação aceite e cada fecho gera um aviso multicast UDP com número de sequência por leilão (por omissão `239.255.0.1:6060`, configurável, grupo único com identificador do leilão no aviso).
- **I2** O cliente acompanha um leilão em tempo real; ao detetar perda na sequência, recupera o estado por TCP (incluindo o número de sequência atual) e continua a mostrar os avisos seguintes uma só vez. Inclui opção para descartar 1 em cada `N` avisos para demonstração.
- **I3** À hora de fecho, sem pedido de ninguém, o servidor fecha o leilão, grava no histórico e anuncia o vencedor (ou «sem vencedor») com atraso até `1 s`.
- **I4** Se o servidor esteve parado à hora de fecho, ao arrancar fecha e anuncia os leilões vencidos.

### Nível Completo (Java RMI)
- **C1** Consola de administração em processo separado via Java RMI (registo criado no servidor noutro porto, ex. `5051`): lista leilões, lista utilizadores com sessão iniciada e cancela um leilão aberto (sem vencedor, gravado no histórico, com aviso multicast e atomicidade partilhada com as *threads* TCP).
- **C2** *Anti-sniping*: licitação aceite nos últimos `N` segundos (`N` configurável, ex. `30 s`) adia o fecho para `agora + N` pelo relógio do servidor (nunca antecipa), anunciado por multicast, refletido em `CONSULTAR` e persistido no histórico.

---

## 4. Requisitos Técnicos

- **Java 17 ou superior**, apenas biblioteca padrão, interface de consola (interface gráfica não é valorizada).
- Compilação e execução por linha de comandos: `javac --release 17 -encoding UTF-8` e `java`.
- Portos a partir de `1024`; **nunca `5000`**. Multicast executado com `-Djava.net.preferIPv4Stack=true`.
- O servidor nunca decide com o relógio de um cliente; o estado partilhado nunca é lido nem alterado sem proteção.

---

## 5. O Que Entregar

Ficheiro ZIP no Moodle (`8240696-8240748.zip`) contendo:
1. **Código-fonte e `README.md`** com comandos para compilar e arrancar do zero, nível declarado e um comando pronto por cenário (reinício, aviso perdido, fecho, cancelamento e *anti-sniping*).
2. **Relatório em PDF (máximo de 6 páginas):** extensões ao protocolo do Anexo A (multicast, pedido de estado, operações RMI), arquitetura, formato e leitura do histórico, decisões de concorrência, consistência e falhas, limitações assumidas, requisitos cumpridos e declaração do uso de IA.

---

## 6. Critérios de Avaliação (0 a 20, 2 valores cada)

| Critério | Nível | O que se verifica |
| :--- | :--- | :--- |
| **G1** Concorrência e atomicidade | Base | Teste de concorrência passa; região crítica e estado partilhado protegidos (incluindo cancelamento) |
| **G2** Protocolo | Base | Anexo A cumprido à letra (`Conformidade.java`); extensões documentadas; mensagem inválida não derruba |
| **G3** Registo e autenticação | Base | Palavra-passe guardada como resumo `SHA-256`; operações exigem sessão |
| **G4** Histórico e recuperação | Base | Parar e reiniciar o servidor repõe o estado |
| **G5** Difusão e perdas | Intermédio | Multicast com sequência; deteção e recuperação por TCP |
| **G6** Tempo e fecho | Base / Intermédio | Recusa tardia; fecho automático pelo relógio do servidor; vencedor anunciado |
| **G7** Administração e *anti-sniping* | Completo | Consola RMI (listar, utilizadores online, cancelar); prolongamento do fecho |
| **G8** Qualidade do código | Todos | Organização e legibilidade; erros claros; sockets, ficheiros e *threads* fechados |
| **G9** Relatório e README | Todos | Reproduz-se do zero; decisões e limitações justificadas |
| **G10** Defesa | Todos (individual) | Explica o percurso de uma licitação e responde a «e se...» |

---

## Anexo A — Resumo do Protocolo Base (TCP, porto `5050`)

- **Formato:** UTF-8, uma mensagem por linha terminada em `\n` (aceita `\r\n`, envia `\n`), máximo `1024` caracteres. Campos separados por 1 espaço; sem espaços no início/fim (exceção: `artigo` no final de `CRIAR`). Comandos em maiúsculas.
- **Campos:** `utilizador` (`3..20` chars `[A-Za-z0-9_]`); `palavra-passe` (`1..64` chars sem espaços/controlo); `id`/`incremento` (`1..999999999`); `base`/`valor` (`0..999999999`); `duração` (`1..86400` s); `artigo` (`1..60` chars, sem espaços no início/fim nem caracteres de controlo).
- **Respostas:** `OK`, `OK <dados>` ou `ERRO <CODIGO> <motivo>` (`SINTAXE`, `VALOR`, `SEM_SESSAO`, `JA_AUTENTICADO`, `CREDENCIAIS`, `EXISTE`, `INEXISTENTE`, `FECHADO`, `PROPRIO`, `BAIXA`, `INTERNO`).
- **Comandos:**
  - `REGISTAR <utilizador> <palavra-passe>` $\rightarrow$ `OK`
  - `LOGIN <utilizador> <palavra-passe>` $\rightarrow$ `OK`
  - `CRIAR <base> <incremento> <duração> <artigo>` $\rightarrow$ `OK id=<id>`
  - `LISTAR` $\rightarrow$ `OK <n>` seguido de `n` linhas `LEILAO <registo>` (por `id` crescente)
  - `CONSULTAR <id>` $\rightarrow$ `OK <registo>`
  - `LICITAR <id> <valor>` $\rightarrow$ `OK n=<k>`
  - `SAIR` $\rightarrow$ `OK` (encerra a ligação)
- **Registo de leilão:** `id=<id> estado=<ABERTO|FECHADO> melhor=<v> vencedor=<u|-> criador=<c> base=<b> incremento=<i> licitacoes=<n> restante=<r> artigo=<texto>`
