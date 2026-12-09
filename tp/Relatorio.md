# Relatório do Trabalho Prático — Leilões em Tempo Real

**Unidade Curricular:** Sistemas Distribuídos (LEI / LSIRC) — 2026/2027 (ESTG · P.Porto)  
**Docente:** Ricardo Costa (`rcosta@estg.ipp.pt`)  
**Autores:** Diogo Costa (`8240696`) e José Costa (`8240748`)  
**Nível Declarado:** **Nível Completo** (inclui Nível Base `B1–B7`, Nível Intermédio `I1–I4` e Nível Completo `C1–C2`)

---

## 1. Arquitetura do Sistema

O sistema foi desenvolvido em **Java 17** recorrendo exclusivamente à biblioteca padrão e a interfaces de consola, organizado em quatro pacotes principais (`comum`, `servidor`, `cliente` e `admin`) mais um pacote de demonstração automatizada (`demo`).

### 1.1 Processos Independentes
1. **Servidor (`servidor.Servidor`)**: processo central e autoridade única de estado e de tempo. Expõe três canais de comunicação em portos configuráveis:
   - **TCP** (porto `5050` por omissão): atende clientes segundo o protocolo textual do Anexo A e a extensão `ESTADO <id>`.
   - **UDP Multicast** (`239.255.0.1:6060` por omissão): difunde avisos assíncronos de licitações aceites, fechos e cancelamentos para um grupo único partilhado por todos os leilões (`TTL = 1`).
   - **Java RMI** (porto `5051` por omissão, distinto do TCP): cria o registo RMI interno (`LocateRegistry.createRegistry`) e publica o objeto remoto `"LeiloesAdmin"` (`AdminRMIImpl`). Mantém uma referência estática forte (`Servidor.adminServicoRef`) para impedir a recolha do objeto remoto pelo *Garbage Collector* (`NoSuchObjectException`) e fixa `java.rmi.server.hostname=localhost` (configurável via `--rmi-host`).
2. **Cliente (`cliente.Cliente`)**: consola interativa que mantém uma ligação TCP persistente ao servidor para comandos síncronos e junta-se ao grupo UDP Multicast para acompanhar leilões em tempo real e recuperar perdas via TCP.
3. **Consola de Administração (`admin.ConsolaAdmin`)**: processo separado e *stateless* (não guarda estado local) que invoca remotamente `AdminRMI` para listar leilões, listar utilizadores com sessão iniciada e cancelar leilões abertos.

### 1.2 Modelo de *Threads*
- **No Servidor:**
  - *Thread* `main`: reconstrói o estado a partir do histórico (`Historico.carregarEAbrir`), fecha e anuncia leilões expirados durante a paragem (`I4`), exporta o serviço RMI e executa o ciclo `ServerSocket.accept()`.
  - *Pool* TCP (`Executors.newCachedThreadPool()`): cria ou reutiliza uma *thread* `AtendedorCliente` por cada ligação TCP ativa (`B1`), garantindo que um número elevado de clientes simultâneos nunca bloqueia por falta de *workers*.
  - *Thread* temporizadora `FechoAutomatico` (`SingleThreadScheduledExecutor`, *daemon*): invoca `estado.fecharLeiloesVencidos()` a cada `150 ms`, assegurando fecho autónomo com atraso muito inferior ao limite de `1 s` (`I3`).
  - *Threads* do *runtime* RMI: atendem chamadas remotas da `ConsolaAdmin`, invocando os mesmos métodos protegidos de `EstadoServidor` que as *threads* TCP.
  - *Thread* `ShutdownServidor` (*shutdown hook*): fecha ordenadamente `ServerSocket`, sockets de clientes ativos (`ConcurrentHashMap.newKeySet()`), *pools*, serviço RMI, `DifusorMulticast` e `Historico` (`G8`).
- **No Cliente:**
  - *Thread* `main`: lê comandos de `System.in`, processa comandos locais (`ACOMPANHAR`, `PARAR`, `DESCARTAR`, `AJUDA`) e envia pedidos na ligação TCP principal.
  - *Thread* `MulticastListener` (*daemon*): recebe datagramas UDP no `MulticastSocket`, valida a sequência por leilão acompanhado e efetua recuperação TCP quando deteta falhas na numeração.

### 1.3 Estado Partilhado
Todo o estado mutável do servidor reside numa instância única de `servidor.EstadoServidor`:
- `utilizadores` (`HashMap<String, String>`): mapeia cada nome de utilizador no resumo hexadecimal `SHA-256` (64 caracteres) da palavra-passe (`B3`).
- `leiloes` (`TreeMap<Integer, Leilao>`): mapeia `id -> Leilao` por ordem crescente de `id` (garantindo a ordenação exigida por `LISTAR` em `O(n)`). Cada `Leilao` guarda `id`, `artigo`, `base`, `incremento`, `criador`, `horaFechoMillis`, `fechado`, `cancelado`, `melhor`, `vencedor`, `licitacoes` e `sequenciaAviso`.
- `sessoesAtivas` (`TreeMap<String, Integer>`): contabiliza quantas sessões TCP autenticadas cada utilizador mantém abertas no momento (permitindo múltiplas ligações do mesmo utilizador sem o remover prematuramente da listagem RMI quando fecha apenas uma delas).
- `proximoId` (`int`): contador monotónico (`1, 2, ...`) para atribuição de identificadores de leilão.

---

## 2. Extensões ao Protocolo do Anexo A

Todos os comandos base do Anexo A (`REGISTAR`, `LOGIN`, `CRIAR`, `LISTAR`, `CONSULTAR`, `LICITAR` e `SAIR`), respetivos limites léxicos, formatos de registo e prioridades de erro (`A.1` a `A.4`) foram implementados sem qualquer alteração, permitindo total interoperabilidade com clientes externos e com `Conformidade.java` (`30/30 PASSA`).

### 2.1 Avisos UDP Multicast (`I1`, `I3`, `C1`, `C2`)
Cada evento relevante num leilão gera um datagrama UTF-8 de uma linha, enviado por `DifusorMulticast` para o grupo único (`239.255.0.1:6060` por omissão). Cada leilão possui o seu próprio contador `seq` (`1, 2, 3, ...`), incrementado em `+1` por cada licitação aceite e em `+1` no evento terminal (fecho por tempo ou cancelamento administrativo):

| Evento | Formato exato do datagrama UDP (UTF-8) |
| :--- | :--- |
| **Licitação aceite** | `AVISO id=<id> seq=<seq> tipo=LICITACAO valor=<val> licitador=<user> restante=<seg> adiado=<true\|false>` |
| **Fecho por tempo** | `AVISO id=<id> seq=<seq> tipo=FECHO melhor=<val> vencedor=<user\|-> licitacoes=<n>` |
| **Cancelamento RMI** | `AVISO id=<id> seq=<seq> tipo=CANCELADO melhor=<val> vencedor=- licitacoes=<n>` |

**Decisão sobre o *anti-sniping* (`C2`):** quando uma licitação é aceite nos últimos `N` segundos (`30 s` por omissão, configurável por `--antisniping`), o prolongamento para `agora + N` é anunciado **no próprio aviso da licitação**, através dos campos `adiado=true` e `restante=<seg>` já recalculado, **sem consumir um número de sequência adicional**. Evita-se assim a perda isolada de um segundo pacote UDP apenas para o adiamento.

### 2.2 Pedido de Estado por TCP (`ESTADO <id>`, `I2`)
Para sincronizar o início do acompanhamento (`ACOMPANHAR <id>`) e recuperar de perdas UDP, foi acrescentado o comando TCP `ESTADO <id>` (não exige sessão iniciada, tal como `CONSULTAR`):
- **Pedido:** `ESTADO <id>\n`
- **Resposta `OK`:** `OK seq=<seqAtual> cancelado=<true|false> id=<id> estado=<ABERTO|FECHADO> melhor=<v> vencedor=<u|-> criador=<c> base=<b> incremento=<i> licitacoes=<n> restante=<r> artigo=<texto>\n`
- **Erros e ordem de verificação:** `SINTAXE` (espaços extra ou falta de argumento) $\rightarrow$ `VALOR` (`id` não numérico ou fora de `1..999999999`) $\rightarrow$ `INEXISTENTE` (leilão não existe).
- **Justificação:** `CONSULTAR` informa `licitacoes=<n>`, mas após um fecho ou cancelamento a sequência multicast vale `licitacoes + 1` e importa distinguir um fecho normal sem licitações de um cancelamento administrativo. `ESTADO <id>` devolve atomicamente `seq` e `cancelado` juntamente com o registo completo do Anexo A.

### 2.3 Operações Remotas Java RMI (`comum.AdminRMI`, `C1`)
A interface remota `AdminRMI`, registada sob o nome `"LeiloesAdmin"` no porto `5051`, define três operações síncronas:

| Método remoto | Mensagem / Retorno | Erros devolvidos e efeito na sequência |
| :--- | :--- | :--- |
| `List<String> listarLeiloes()` | Lista ordenada por `id` com `<registo_Anexo_A> seq=<seq> cancelado=<bool>` (após fechar expirados). | `RemoteException` (falha de rede RMI). Não altera sequência (exceto fechos expirados detetados). |
| `List<String> listarUtilizadoresOnline()` | Lista ordenada de utilizadores com $\ge 1$ sessão TCP autenticada ativa. | `RemoteException` (falha de rede RMI). Sem efeito em leilões. |
| `String cancelarLeilao(int id)` | `"OK leilao <id> cancelado (seq=<seq>)"` se aberto; grava no histórico, define `estado=FECHADO`, `vencedor=-`, `restante=0` e difunde multicast `tipo=CANCELADO`. | `"ERRO INEXISTENTE ..."`, `"ERRO FECHADO ..."` (se já fechou ou expirou), `"ERRO INTERNO ..."` (falha de disco) ou `RemoteException`. Incrementa `seq` em `+1` apenas em caso de `OK`. |

---

## 3. Formato do Ficheiro de Histórico e Recuperação no Arranque

A persistência (`servidor.Historico`, ficheiro `historico.log` por omissão) segue uma estratégia **Write-Ahead Log (WAL)** em texto UTF-8, sem base de dados externa (`B7`).

### 3.1 Estrutura dos Registos
Cada evento confirmado é gravado numa linha com campos separados por tabulação (`\t`) e terminada pela sentinela explícita `\tEND\n` (segura porque as regras do Anexo A proíbem caracteres de controlo, incluindo `\t`, `\r` e `\n`, em utilizadores e artigos):

```text
USER	<utilizador>	<resumo_sha256_hex_64_chars>	END
CRIAR	<id>	<criador>	<base>	<incremento>	<horaFechoMillis>	<artigo>	END
LICITAR	<id>	<licitador>	<valor>	<numOrdem>	<novaHoraFechoMillis>	<seqAviso>	END
FECHAR	<id>	<vencedor>	<seqAviso>	END
CANCELAR	<id>	<seqAviso>	END
```

- **Confidencialidade (`B3`):** `USER` armazena apenas o resumo `SHA-256` (`MessageDigest`); a palavra-passe nunca é escrita em ficheiro nem em logs.
- **Persistência de prazos (`I3`, `C2`):** `CRIAR` e `LICITAR` gravam o instante absoluto `horaFechoMillis` (época Unix do relógio do servidor), preservando a duração original e qualquer prolongamento *anti-sniping* após reinício.

### 3.2 Algoritmo de Leitura no Arranque (`Historico.carregarEAbrir`)
1. O servidor lê os bytes existentes de `historico.log` e percorre-os linha a linha com um `CharsetDecoder` UTF-8 estrito (`CodingErrorAction.REPORT`), registando `ultimoOffsetValido` após cada linha íntegra.
2. Uma linha só é aceite se terminar em `\n`, terminar no token `END` e respeitar o formato e tipos numéricos do respetivo registo, invocando os métodos `aplicar*Historico` de `EstadoServidor` (que repõem utilizadores, `proximoId`, leilões, melhores ofertas, vencedores, contadores `seq` e estados fechados/cancelados).
3. **Tolerância a última linha truncada (`B7`):** se o servidor tiver morrido a meio de uma escrita, a última linha não terá `\tEND\n` (ou terá bytes UTF-8 incompletos). O carregador deteta que se trata da última linha do ficheiro, emite aviso em `System.err`, ignora o registo incompleto e **trunca o ficheiro em `ultimoOffsetValido`** (`FileChannel.truncate`), abrindo de seguida o `FileOutputStream` em modo *append* limpo.
4. **Leilões vencidos durante a paragem (`I4`):** logo após carregar o histórico e antes de abrir o `ServerSocket`, o servidor chama `estado.fecharLeiloesVencidos()`, gravando `FECHAR` no histórico e emitindo o aviso multicast `tipo=FECHO` para todos os leilões cuja `horaFechoMillis` já tenha sido ultrapassada.

---

## 4. Decisões de Concorrência, Consistência e Falhas

### 4.1 Concorrência (Região Crítica e Justificação)
- **Ficheiro e métodos da região crítica:** `src/servidor/EstadoServidor.java`, através de métodos `synchronized` no monitor intrínseco da instância única de `EstadoServidor`: `registar`, `login`, `terminarSessao`, `criarLeilao`, `listar`, `consultar`, `estadoEstendido`, `licitar`, `fecharLeiloesVencidos`, `adminListarLeiloes`, `adminListarUtilizadoresOnline` e `adminCancelarLeilao` (complementados por `synchronized` em `Historico.escreverRegisto` e `DifusorMulticast.enviar`).
- **Porquê esta escolha:**
  1. **Exclusão mútua transversal a todos os subsistemas:** as *threads* TCP (`AtendedorCliente`), as *threads* Java RMI (`AdminRMIImpl`) e a *thread* `FechoAutomatico` competem todas pelo mesmo monitor, garantindo que o estado partilhado nunca é lido nem alterado sem proteção (`G1`).
  2. **Alinhamento entre estado, WAL e sequência UDP:** como a validação de negócio, a escrita `flush` no histórico, a mutação em memória e o envio do datagrama multicast decorrem dentro da mesma secção crítica, a ordem das linhas em `historico.log` e a ordem dos números `n` e `seq` coincidem sempre, eliminando condições de corrida e *deadlocks*.
  3. **Desacoplamento do I/O de rede TCP:** a leitura de bytes do socket (`AtendedorCliente.lerLinha`), a verificação de tamanho (`<= 1024` caracteres) e as validações de `SINTAXE`, `SEM_SESSAO` e `VALOR` executam-se **fora** do monitor de `EstadoServidor`. Assim, clientes lentos ou inativos na rede nunca bloqueiam o processamento dos restantes clientes.

### 4.2 Consistência («Aceite» e Concorrência Licitação vs. Cancelamento)
- **Significado de licitação «aceite»:** uma licitação só é considerada aceite quando, dentro de `EstadoServidor.licitar`, passa todas as validações pela ordem do Anexo A (incluindo verificação do relógio do servidor `agora < l.horaFechoMillis` e ausência de cancelamento) **e** o registo `LICITAR` fica escrito e *flushed* em `historico.log` antes de o servidor atualizar o objeto `Leilao` e enviar `"OK n=<k>"` ao cliente. Se a gravação em disco falhar (`IOException`), o método responde `"ERRO INTERNO ..."` e o estado em memória permanece intacto; uma licitação inválida nunca altera estado nem histórico.
- **Quem ganha quando `LICITAR` (TCP) e `cancelarLeilao` (RMI) chegam ao mesmo tempo:** como `licitar` e `adminCancelarLeilao` adquirem o mesmo monitor (`this` em `EstadoServidor`), são estritamente serializados pela ordem de entrada na região crítica:
  - *Caso 1 — `licitar` adquire o monitor primeiro:* a licitação é validada, gravada no histórico (`n=k`, `seq=s`), difundida via multicast e recebe `"OK n=<k>"`. De seguida, `adminCancelarLeilao` entra no monitor, grava `CANCELAR` (`seq=s+1`), marca `fechado=true`, `cancelado=true` e `vencedor="-"` (preservando `melhor` e `licitacoes=k`, pelo que a licitação confirmada não se perde dos registos) e difunde `tipo=CANCELADO` (`seq=s+1`). Qualquer licitação subsequente recebe `ERRO FECHADO`.
  - *Caso 2 — `adminCancelarLeilao` adquire o monitor primeiro:* o leilão é marcado `fechado=true` e `cancelado=true`, gravado em disco e confirmado à consola RMI. Quando `licitar` entra imediatamente depois, encontra `l.fechado == true` e é rejeitada com `"ERRO FECHADO leilao ja fechou"`.

### 4.3 Comportamento Perante Falhas
- **Falha ou desconexão abrupta de Cliente:** `AtendedorCliente` captura `EOF` ou `IOException`, fecha o socket (`try-with-resources`) e executa sempre o bloco `finally`, invocando `estado.terminarSessao(utilizadorAtual)` para decrementar/remover a sessão ativa e libertar recursos. Entradas mal formadas ou linhas com mais de 1024 caracteres recebem `ERRO SINTAXE` sem fechar a ligação nem afetar o servidor (`B2`).
- **Falha ou reinício do Servidor:** tudo o que recebeu `OK` está persistido em `historico.log`; uma eventual última escrita interrompida a meio (cujo cliente nunca chegou a receber `OK`) é limpa automaticamente no arranque (`B7`), e os leilões entretanto expirados são fechados e anunciados (`I4`). Clientes ligados no momento da queda detetam o fecho do stream TCP (`readLine() == null`) e encerram de forma controlada.
- **Perda (ou duplicação) de Aviso Multicast UDP:** no cliente (`Cliente.escutarMulticast`), o mapa sincronizado `acompanhados` guarda o último `seq` visto por leilão. Datagramas com `seq <= ultimo` são descartados (evitando duplicados). Se `seq == ultimo + 1`, o aviso é impresso em tempo real e `ultimo` avança. Se `seq > ultimo + 1`, o cliente deteta a perda, abre uma ligação TCP curta com `ESTADO <id>`, atualiza `ultimo = max(ultimo, seqTcp)`, exibe o estado atual recuperado uma única vez e retoma a exibição exata dos avisos seguintes (`seq > ultimo`), sem duplicações (`I2`). A opção `--descartar <N>` (ou comando local `DESCARTAR <N>`) permite descartar 1 em cada `N` avisos recebidos para demonstrar esta recuperação.

---

## 5. Limitações Assumidas

1. **Histórico *append-only* sem compactação periódica:** `historico.log` cresce linearmente com o número total de eventos e é relido na íntegra no arranque. É simples, auditável e instantâneo à escala do trabalho prático, mas num sistema contínuo de larga escala exigiria *snapshots* (*checkpointing*) para limitar o tempo de recuperação.
2. **Garantia de escrita via `flush()` do sistema operativo:** cada operação faz `out.flush()` para o sistema operativo antes de responder `OK` (resistindo ao término abrupto da JVM), optando por não invocar `FileDescriptor.sync()` em cada licitação para não penalizar a latência sob concorrência intensa.
3. **Monitor único ao nível do servidor (`EstadoServidor`):** serializa operações mesmo entre leilões independentes. Esta opção privilegia simplicidade e ausência garantida de *deadlocks* face a operações transversais (`LISTAR`, temporizador de fecho); para milhares de leilões simultâneos com tráfego elevado poder-se-ia evoluir para bloqueios finos por leilão.
4. **Segurança de transporte e alcance de rede:** o protocolo do Anexo A opera em texto claro sobre TCP, a consola RMI assume acesso administrativo local/confiável (sem autenticação RMI dedicada) e o `MulticastSocket` usa `TTL = 1` (rede local/`localhost`, conforme previsto no enunciado).
5. **Anúncios UDP no arranque (`I4`):** os avisos `tipo=FECHO` emitidos no arranque para leilões vencidos durante a paragem só são recebidos por clientes que já estejam à escuta no grupo multicast nesse instante; clientes que arranquem depois obtêm o estado fechado através de `CONSULTAR`, `LISTAR` ou `ACOMPANHAR`/`ESTADO`.

---

## 6. Requisitos Cumpridos

| Código | Nível | Requisito | Estado e Verificação |
| :---: | :---: | :--- | :--- |
| **B1** | Base | Servidor TCP concorrente (`newCachedThreadPool`), porto configurável (`5050` omissão). | Cumprido (`Servidor`, `AtendedorCliente`) |
| **B2** | Base | Protocolo do Anexo A cumprido à letra; erros sem queda do servidor. | Cumprido (`Conformidade`: `9/9 [N]`, `21/21 [E]`) |
| **B3** | Base | `REGISTAR` e `LOGIN`; palavras-passe guardadas apenas como resumo `SHA-256`. | Cumprido (`EstadoServidor.sha256`, `Historico`) |
| **B4** | Base | Comandos `CRIAR`, `LISTAR`, `CONSULTAR` e `LICITAR` com formato exato. | Cumprido (`Conformidade` + `Cliente`) |
| **B5** | Base | Licitação atómica sob concorrência (sem perdas nem sobreposições). | Cumprido (`DemoCenarios concorrencia`, 20 *threads*) |
| **B6** | Base | Rejeição de licitações em leilão fechado (`agora >= horaFechoMillis`). | Cumprido (`EstadoServidor.licitar`, `Conformidade`) |
| **B7** | Base | Histórico WAL em ficheiro antes de `OK`; reposição e tolerância a linha truncada. | Cumprido (`Historico`, `DemoCenarios reinicio-prep`) |
| **I1** | Intermédio | Difusão UDP Multicast com `seq` por leilão para licitações e fechos (`239.255.0.1:6060`). | Cumprido (`DifusorMulticast`, `EstadoServidor`) |
| **I2** | Intermédio | Acompanhamento em tempo real, simulação `--descartar N` e recuperação TCP (`ESTADO`). | Cumprido (`Cliente`, `DemoCenarios aviso-perdido`) |
| **I3** | Intermédio | Fecho automático pelo relógio do servidor (atraso $\le 1\text{ s}$, ciclo de `150 ms`). | Cumprido (`Servidor`, `DemoCenarios fecho`) |
| **I4** | Intermédio | Fecho e anúncio no arranque dos leilões vencidos durante paragem do servidor. | Cumprido (`Servidor.main` arranque) |
| **C1** | Completo | Consola separada via Java RMI (`5051`): listar leilões, utilizadores online e cancelar. | Cumprido (`ConsolaAdmin`, `DemoCenarios cancelamento`) |
| **C2** | Completo | *Anti-sniping* nos últimos `N` s (`30 s` omissão), persistido e anunciado por multicast. | Cumprido (`EstadoServidor`, `DemoCenarios anti-sniping`) |

---

## 7. Fontes e Declaração do Uso de Inteligência Artificial

### 7.1 Fontes Consultadas
- Enunciado oficial do Trabalho Prático (*Leilões em tempo real*, Sistemas Distribuídos 2026/2027) e verificador público `Conformidade.java`, da autoria do docente Ricardo Costa (ESTG — P.Porto).
- Materiais e fichas laboratoriais da unidade curricular de Sistemas Distribuídos (sockets TCP, UDP Multicast, concorrência em Java e Java RMI — PL05).
- Documentação oficial da plataforma **Java SE 17** (Oracle): pacotes `java.net`, `java.io`, `java.nio`, `java.rmi`, `java.security.MessageDigest` e `java.util.concurrent`.

### 7.2 Declaração do Uso de Inteligência Artificial
Em cumprimento das secções 5 e 7 do enunciado, declara-se que foram utilizadas ferramentas de assistência baseadas em Inteligência Artificial (modelos de linguagem / assistente de programação) como apoio ao desenvolvimento nas seguintes tarefas:
- **Onde:** organização modular inicial dos pacotes (`servidor`, `cliente`, `admin`, `comum` e `demo`), bateria de demonstração automatizada (`src/demo/DemoCenarios.java`) e revisão formal da documentação (`README.md` e presente relatório).
- **Para quê:** apoio na estruturação limpa do código, verificação sistemática dos casos de fronteira do protocolo do Anexo A (tratamento de linhas com mais de 1024 caracteres UTF-8, truncagem segura do ficheiro de histórico `WAL` e sincronização entre recuperação TCP e stream UDP Multicast), criação de scripts de teste rápido por cenário e revisão linguística/formatação técnica do relatório.

Todas as decisões arquiteturais, mecanismos de sincronização, estruturas de protocolo e código-fonte entregue foram revistos, testados integralmente com `Conformidade.java` e cenários concorrentes, e são compreendidos por ambos os elementos do grupo.
