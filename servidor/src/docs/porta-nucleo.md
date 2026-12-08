# Núcleo da porta (Degrau C, passo 4, parte B; rodada 3 depois da segunda revisão de concorrência)

Pacote `hoshiestar.j21.porta` (bytecode 65, fontes em `servidor/src/main/java21/hoshiestar/j21/porta/`). Sem Minecraft: o
jogo entra só por interfaces. Os adaptadores reais e os ganchos nos 4 caminhos são do passo 5; o dreno no tick, a
bandeira de parada no `stopServer`/`RestartCommand` e a ligação da A10 são do passo 6. Desenho: `docs/13-plano-degrau-c.md`
§2 a §4, §9 a §11, §23. Testes: `servidor/src/test/j21/teste-nucleo-porta.bash` (o `test.sh` o roda como "recurso j21").

Palavras: **principal** = a thread do tick; **thread de fora** = qualquer outra que não é exceção; **involucro** =
método de forma livre que pode ter `try/finally` (`CPS.loadChunk(II,Runnable)`, `CW.loadChunk(IIZ)`, `CIP.callStage2`);
**jogo** = tudo que está atrás das interfaces.

## 1. Peças

| Classe | Papel |
|---|---|
| `Portas` | comum a todos os mundos: `QuemE`, `SeguraTrava`, `Relogio`, `Diario`, bandeira de parada, "primeiro tick acabou", estado por thread (`ThreadLocal<PilhaThread>`), lista de mundos, gancho de teste. A regra "quem executa" fica aqui, num lugar só (`quemExecuta`, pendência 32) |
| `PortaMundo` | um por mundo: registro por chunk (`ConcurrentHashMap<Long, Entrada>`), fila do dreno (`ConcurrentLinkedQueue<Pedido>`), modo (`AtomicReference<Modo>`), parâmetros (fixos até o boot), contadores, amostras de pilha |
| `Entrada` | estado do chunk em trânsito: `estado`, `dono`, `comFinally`, `pedidoPor`, `objeto` em construção, marca `erroAninhado` |
| `Pedido` | pedido entregue ao dreno, com estado atômico (`NA_FILA`, `EM_EXECUCAO`, `PRONTO`, `DESISTIU_PRAZO`, `DESISTIU_PARADA`, `DESISTIU_REBAIXOU`, `CANCELADO`) e um `CountDownLatch` |
| `Bilhete` | resposta ao gancho: `EXECUTAR`, `ENTREGUE`, `DEVOLVER`, `CANCELADO`, mais o motivo (`Executa`) |
| `Estado` | tipo completo (Q6); o C usa `PEDIDO`, `CARREGANDO`, `PRONTO`, `DESCARREGANDO`. "Fora" = sem entrada |
| `Modo` | `CONTAR` < `PRINCIPAL` < `CORRIGIR` (ordem de segurança; só se desce em execução) |
| `Parametros` | record imutável: `avisoEsperaMs`, `prazoMs`, `recuoMs`, `travaNaoEntrega`, `aninhadoGeracaoErro`, `aninhadoEtapa2Devolver` |
| `ErroAninhado` | `extends Error` (opção (b) do aninhado, §3.4) |
| `QuemE`, `GuardaB`, `SeguraTrava`, `CargaNaPrincipal`, `Diario`, `Relogio` | interfaces do jogo (falsas nos testes) |
| `QuemEPadrao`, `TravaPorMX` | implementações reais só com JDK: prefixo `"Chunk I/O Executor Thread"`, `Thread.holdsLock(gerenciador)`, `ThreadMXBean.getThreadInfo(long[], true, false)` e `getLockOwnerId` |
| `Contador`, `Contadores`, `Amostras`, `GanchoTeste` | pontos de observação |

## 2. Contrato dos métodos públicos

"Qualquer" = pode ser chamado de qualquer thread. Nenhum método segura trava da porta ao chamar o jogo.

### `Portas`

| Método | Quem chama | Contrato |
|---|---|---|
| `new Portas(quem, trava, relogio, diario)` | boot | nenhum argumento nulo |
| `novoMundo(nome, modo, params, guarda, carga)` | qualquer (boot do mundo) | cria e registra o `PortaMundo` |
| `levantarParada()` | qualquer (passo 6: começo de `stopServer`, `RestartCommand`) | pode ser chamada mais de uma vez. **Toda** chamada escreve a bandeira e **depois** acorda todo pedido `NA_FILA` de todos os mundos (→ `DESISTIU_PARADA`), e só volta depois de varrer todos (sem atalho "já levantada": uma segunda chamada não volta enquanto a primeira ainda varre; a troca de cada pedido é atômica, então ninguém acorda duas vezes). Pedido `EM_EXECUCAO` não é acordado. Depois dela, pedido novo de thread de fora executa na hora (`Executa.PARADA`) |
| `fimDoPrimeiroTick()` | principal, fim do 1º tick | antes disso, `principal`/`corrigir` tratam a thread de fora como `contar` (`Executa.BOOT`) |
| `definirGancho(g)` | só testes | ponto de observação (§6) |
| `paradaEmCurso()`, `primeiroTickFeito()`, `mundos()` | qualquer | leitura |

### `PortaMundo` (o gancho do passo 5 só chama estes)

| Método | Quem chama | Contrato |
|---|---|---|
| `entrada(x, z, sincrona)` → `Bilhete` | qualquer thread, no começo do involucro, **depois** da guarda do B e **só se o chunk não está no mapa** | (1) X `CARREGANDO` com dono = esta thread → aninhado: nunca espera; `contar`/`principal`: `EXECUTAR` (segue como hoje, conta 1 vez); `corrigir`: `DEVOLVER` o objeto em construção ou lança `ErroAninhado` e marca a entrada. Contra entrada "sem finally": só conta, em todo modo; se a pilha da thread está vazia, é "órfã provável": a entrada é trocada e a carga roda **nesta thread** (`Executa.ORFA_PROVAVEL`), sem entregar nem esperar, em todo modo (pode ser um aninhado verdadeiro, ver §8). (2) X `PEDIDO` desta thread → o mesmo pedido continuando: `EXECUTAR` sem registrar. (3) Senão "quem executa": executa aqui (`EXECUTAR`; com `sincrona` registra X `PEDIDO`, dono = esta thread, se ninguém mais o tem; se outra thread o tem: cruzado, conta **uma vez por pedido** (marca de cruzado na pilha até a `saida`; o começo do corpo do mesmo pedido não conta de novo), não registra, não espera) ou entrega ao dreno e espera (§3). O bilhete **sempre** vai a `saida` no `finally` do involucro, na mesma thread. `sincrona=false` (pedido assíncrono com o chunk no disco) não registra nada. **Bilhete com `releiaMapa()`** (as voltas: `VOLTA_PRAZO`, `VOLTA_PARADA`, `VOLTA_REBAIXOU`, `TRAVA`, e o `ERRO_NOSSO` que cair numa volta): a thread esperou (fila, portão do B) e o "não está no mapa" que o involucro leu antes de `entrada` pode ter ficado velho. O involucro **tem de** ler o mapa de novo, **depois** de `entrada` voltar e antes de carregar; se X já está lá, segue o ramo "já no mapa" de hoje (devolve o objeto do mapa; com `runnable`, roda-o: CPS:207-213 [V, fonte do fork em `eclipse/cauldron`]) e não carrega; o bilhete continua indo à `saida`. Uma carga de X que acabou antes é vista pela releitura. Uma que começa depois: no pedido síncrono sem cruzado, `entrada` já registrou X "pedido" desta thread e a outra carga o vê (cruzado: conta, as duas carregam, §3.5; o passo 7 trata); no pedido assíncrono e no cruzado nada desta thread fica registrado, e as duas carregam como hoje. Sem a releitura a principal carregava X durante a espera, a thread voltava e publicava por cima (bloco perdido; sonda V1 da segunda revisão) |
| `saida(bilhete)` | a mesma thread, no `finally` do involucro | tira a entrada desta thread da pilha da thread e do registro **só se ainda for a dela** (`reg.remove(k, minha)`); na marca de cruzado, tira antes a entrada que o corpo `ORIGINAL` criou debaixo dela. Bilhete sem entrada: nada. Nunca lança |
| `comecoCorpo(x, z, objeto, lugar)` → `Bilhete` | a thread que carrega, no começo do corpo: `ETAPA2` (`callStage2` depois do teste de `null`, `objeto` = o chunk), `ORIGINAL` (`originalLoadChunk`, depois de ler o mapa), `CW` (involucro de CW antes de `safeLoadChunk`) | X `PEDIDO` desta thread → passa a `CARREGANDO` (guarda `objeto`). X `CARREGANDO` desta thread → aninhado (como acima; se o mesmo pedido aninhado já foi contado no involucro, segue sem contar de novo). X de outra thread em trânsito → cruzado, conta. Sem entrada: cria `CARREGANDO` (`ETAPA2`/`CW` com finally: o bilhete tem entrada e vai a `saida` no `finally` de quem chamou; `ORIGINAL`: "sem finally", nenhum `finally` novo em `originalLoadChunk`, R14; fora da principal conta `ORIGINAL_DIRETO_FORA_DA_PRINCIPAL`). Exceção: `ORIGINAL` debaixo da marca de cruzado do involucro deste mesmo pedido (a carga da outra thread acabou antes do corpo): a entrada nasce "com finally", presa à marca, e a `saida` da marca a tira (senão um aninhado verdadeiro contra ela viraria órfã provável) |
| `objetoMontado(x, z, objeto)` | a thread que carrega, gancho em `ACL.loadChunk` depois de ACL:91 | guarda o objeto na entrada `CARREGANDO` desta thread; nela a opção (b) fica proibida (o aninhado recebe `DEVOLVER` mesmo com `aninhado_etapa2: erro`). **`objeto = null` limpa** o objeto guardado: o gancho do passo 5 **tem de** chamar `objetoMontado(x, z, null)` quando a leitura falha depois de o ACL montar o objeto (`safeLoadChunk` devolve `null`, CPS:375) e a geração vai começar; sem isso um aninhado na geração recebe `DEVOLVER` do objeto descartado (o que for escrito nele some) em vez do `ErroAninhado` |
| `vaiPublicar(x, z, ocupadaPorOutro)` | a thread que carrega, logo antes de pôr no mapa | entrada desta thread com a marca `erroAninhado` → lança `ErroAninhado` de novo (alguém engoliu o primeiro). `ocupadaPorOutro` só conta (recusar é do passo 7) |
| `pronto(x, z)` | a thread que carrega, depois de pôr no mapa | entrada desta thread → `PRONTO`; se "sem finally", sai aqui (remoção condicional) |
| `descarregando(x, z)` / `fora(x, z)` | quem descarrega (principal) | só registro (Q4a); `fora` tira só a entrada `DESCARREGANDO` desta thread. Carga nova por cima de `DESCARREGANDO` troca a entrada e conta |
| `drenar()` → n | **só a principal**, nos pontos fixos do tick, **com a fase do B fechada** (o núcleo não confere a fase: pré-condição do gancho do passo 6) | **tem fim próprio:** tira da fila no máximo N pedidos, N = tamanho da fila no começo do dreno (os já desistidos contam e são pulados); **quem chega durante o dreno espera o próximo ponto de dreno, com o prazo correndo**. Para cada pedido, troca `NA_FILA → EM_EXECUCAO`; se venceu, chama `CargaNaPrincipal.carregar(x, z)` sem trava nossa, guarda resultado ou erro, `PRONTO`, acorda quem espera; se perdeu, pula. Fora da principal não faz nada e conta `DRENO_FORA_DA_PRINCIPAL`. (Na rodada 1 o dreno esvaziava a fila "inclusive o que chega durante": threads pedindo em laço prendiam a principal no dreno, 800 pedidos e 4 s numa chamada) |
| `cancelar(x, z, runnable)` → n (`cancelar(x, z)` = runnable nulo) | qualquer (como `dropQueuedChunkLoad`, que só tira o `Runnable` de uma carga assíncrona posta por `queueChunkLoad`: `ChunkIOExecutor.java:20-22`, `AsynchronousExecutor.drop` 266-282, chamado só pelo `PlayerManager` [V]) | só pedido **assíncrono** (`sincrona=false`) do MESMO `Runnable` (passo 5, obrigação 36g: quem larga um `Runnable` não larga o de outro; `runnable` nulo casa só com pedido assíncrono registrado SEM `Runnable`, por identidade; `cancelar(x, z)` só serve aos testes, pois todo pedido assíncrono do jogo tem `Runnable`): `NA_FILA → CANCELADO`; quem esperava recebe `CANCELADO`. Pedido síncrono nunca é cancelado (quem pediu precisa do chunk; hoje a carga síncrona não tem como ser largada). `EM_EXECUCAO` não cancela |
| `rebaixar(modo, motivo)` → bool | qualquer (comando; 3 erros nossos) | só para igual ou mais seguro (subir devolve `false`). Indo para `contar`, escreve o modo **e depois** acorda os `NA_FILA` (→ `DESISTIU_REBAIXOU`) |
| `fimDoTick()` → n | principal, fim do tick | conta as entradas "sem finally" que sobraram (só conta) |
| `modo()`, `motivoModo()`, `parametros()`, `contadores()`, `amostras()`, `tamanhoFila()`, `tamanhoRegistro()`, `entradaDe(x,z)`, `entradas()`, `pilhaDaThreadAtual()` | qualquer | leitura (comando `estado`/`quem`/`pilhas`, testes) |
| `chave(x, z)` (estático) | qualquer | x nos 32 bits altos, z nos baixos |

### Interfaces do jogo (o que o adaptador tem de cumprir)

| Interface | Chamada por | Regra |
|---|---|---|
| `QuemE.principal()`, `threadDeES()`, `seguraGerenciador()`, `threadPrincipal()` | a própria thread, sobre ela mesma | não bloqueia, não chama a porta |
| `GuardaB.passar()` | a thread que vai carregar ela mesma depois de esperar (prazo, parada, rebaixamento) e na A10 | pode bloquear (portão do B); deve anotar o que a guarda real anota (`GanchosAdiados.naoDescarregar`); não chama a porta |
| `SeguraTrava.seguraMonitor()` | a thread que iria entregar, só com `trava_nao_entrega` | só monitores (custo ~60 µs) |
| `SeguraTrava.principalPresaPor(t)` | a thread que espera, na fatia vencida | só diagnóstico |
| `CargaNaPrincipal.carregar(x, z)` | só o dreno (principal) | carrega pelo caminho normal (passa de novo pelo involucro como pedido da principal) |
| `Diario.aviso(texto, erro)` | qualquer | não chama a porta; se lançar, o aviso some e o pedido segue |

## 3. A espera da thread de fora (a única espera da porta)

1. Entra na fila (`offer`), conta `ENTREGUES`, e **relê** a bandeira de parada e o modo (fecha a janela entre a decisão e
   o `offer`: `levantarParada`/`rebaixar` escrevem o campo volátil antes de varrer a fila; a thread enfileira antes de
   reler; pelo menos um dos dois vê o outro).
2. Espera em fatias de `avisoEsperaMs`; cada fatia vencida conta `FATIAS_VENCIDAS` e manda ao `Diario` as pilhas dela e
   da principal; se `principalPresaPor(eu)`, conta `TRAVA_PROVAVEL` e o aviso começa com "TRAVA PROVAVEL".
3. Prazo (`prazoMs`) **só com o pedido `NA_FILA`**: troca `NA_FILA → DESISTIU_PRAZO`; se venceu, tira o pedido da fila,
   entra em recuo por `recuoMs` (estado por thread, relógio `Relogio`), passa pela guarda do B e carrega ela mesma
   (`VOLTA_PRAZO`). Se perdeu a troca (a principal pegou), espera o fim, sem prazo.
4. Saídas: `PRONTO` → `ENTREGUE` com o objeto (conta `Executa.ENTREGUE` também quando a carga na principal lançou; aí o
   mesmo `Throwable` é relançado nesta thread); `CANCELADO` → `CANCELADO`; `DESISTIU_PARADA`/`DESISTIU_REBAIXOU` → guarda
   do B e carrega (`VOLTA_PARADA`, `VOLTA_REBAIXOU`).
5. Toda volta (prazo, parada, rebaixamento e a A10) devolve `EXECUTAR` com `releiaMapa()`: o involucro relê o mapa antes de
   carregar (§2). No caminho da geração o próprio `originalLoadChunk` já relê o mapa no começo (CPS:219-222 [V]; por isso a
   sonda V1 passava ali); nos caminhos do disco (`syncChunkLoad` → `callStage2`) e de `CW.loadChunk` (`safeLoadChunk`) não, e sem a releitura
   a carga feita durante a espera era publicada de novo por cima.
6. Interrupção: a espera não é interrompível (a carga de hoje também não); a marca de interrupção volta no fim. A
   interrupção nunca tira o pedido da fila sem a troca atômica (teste `interrupcao`, nos estados `NA_FILA` e `EM_EXECUCAO`).

Ordem de "quem executa" (`Portas.quemExecuta`): principal → (a) E/S → (b) gerenciador → (c) parada → modo `contar` →
antes do 1º tick → recuo → A10 (só com `trava_nao_entrega`; carrega pela guarda do B) → entrega. Pedido aninhado e "mesmo
pedido" são decididos antes e nunca esperam; a órfã provável passa por "quem executa", mas se o resultado seria entregar
(ou A10) ela carrega aqui (`ORFA_PROVAVEL`).

## 4. Invariantes

- **I1 Sem trava nossa.** O pacote não usa `synchronized`, `Lock` nem `wait`. Estado compartilhado só em
  `ConcurrentHashMap`, `ConcurrentLinkedQueue`, `AtomicInteger`/`AtomicReference`/`AtomicLongArray`, `LongAdder` e
  campos voláteis. Conferido no bytecode (`teste-nucleo-porta.bash`, `javap -c -p -v`: nenhum `monitorenter`, nenhum método
  com `ACC_SYNCHRONIZED` (método `synchronized` não gera `monitorenter`), nenhum `java/util/concurrent/locks/` nem
  `Object.wait`) e com `ThreadMXBean` ao chamar o jogo falso, a guarda e o `Diario` (monitores em toda conferência;
  sincronizadores em toda no `TesteNucleoPorta` e em 1 de 16 nas cargas grandes da bateria, porque cada pedido de
  sincronizadores passeia pelo heap inteiro).
- **I2 Escrita só pelo dono.** `estado`, `objeto`, `objetoPermiteErro` e `erroAninhado` de uma `Entrada` só são escritos
  pela thread `dono`. Outras threads só leem.
- **I3 Remoção condicional.** Entrada sai do registro só por `reg.remove(k, ela)` ou `reg.replace(k, velha, nova)`;
  nunca por chave sozinha. O `finally` de um involucro nunca tira a entrada de outra thread.
- **I4 Pilha por thread.** Só a própria thread mexe na sua `PilhaThread`. Empilha em `entrada`/`comecoCorpo` quando
  devolve bilhete com entrada; desempilha em `saida` (no `finally`). Entrada "com finally" desta thread que não está na
  pilha é anomalia (`ANOMALIA_PILHA`) e é trocada. "Fora de qualquer corpo" = pilha sem entrada de carga.
- **I5 Aninhado nunca espera** (todo modo). Só o `corrigir` muda o fluxo (`DEVOLVER` ou `ErroAninhado`). Contra entrada
  "sem finally" só conta, em todo modo; com a pilha vazia, ela é trocada (`ORFA_PROVAVEL`) e a carga roda na própria
  thread, sem entregar nem esperar. A marca de cruzado na pilha é de outro tipo e nunca esconde um aninhado: nem pelo
  começo do corpo, nem pela entrada que o corpo `ORIGINAL` cria debaixo dela (nasce "com finally", presa à marca).
- **I6 Posse atômica.** Um `Pedido` sai de `NA_FILA` uma vez só (CAS). Só quem vence age: a principal executa, ou a
  thread de fora volta, ou o cancelamento/parada/rebaixamento a acorda. Nunca carga dupla por desistência.
- **I7 Prazo só antes do começo.** Com `EM_EXECUCAO` a thread espera o fim (só fatias).
- **I8 Toda volta passa pela guarda do B** (prazo, parada, rebaixamento, A10), sem trava nossa.
- **I14 Toda volta relê o mapa.** O bilhete de toda volta sai com `releiaMapa()`; o involucro relê o mapa depois de
  `entrada` e não carrega o que já está lá (contrato do involucro; o núcleo não vê o mapa).
- **I9 Nenhuma thread espera a carga de outra**, salvo a thread de fora esperando a principal no dreno. A principal nunca
  espera (sempre `Executa.PRINCIPAL`).
- **I10 Modo só desce em execução**; 3 erros do nosso código em 1 min (`erroNosso`) levam o mundo a `contar` (3 espalhados
  por mais de 1 min, não).
- **I12 Escreve antes de varrer.** `levantarParada` e `rebaixar` escrevem o campo volátil (bandeira, modo) **antes** de
  varrer a fila de **cada** mundo; a thread de fora enfileira antes de reler. Um pedido que entra logo depois da varredura
  vê o valor novo e se acorda sozinho. Toda chamada de `levantarParada` varre todos os mundos antes de voltar.
- **I13 Dreno com fim.** Uma chamada de `drenar()` executa no máximo o que estava na fila no começo dela.
- **I11 Erro do nosso código** (RuntimeException na decisão, no registro ou na saída): conta, avisa e o pedido segue o
  caminho de hoje (`Executa.ERRO_NOSSO`, sem registro). `ErroAninhado` é `Error` e não é apanhado.

## 5. Contadores (`contadores().valor(Contador.X)`, `executa(Executa.X)`, `foto()`)

`Contador`: `PEDIDOS`, `ANINHADO`, `ANINHADO_SEM_FINALLY`, `ORFA_PROVAVEL`, `ANOMALIA_PILHA`, `ANOMALIA_ORDEM`,
`MESMO_PEDIDO`, `CRUZADO`, `ENTREGUES`, `FATIAS_VENCIDAS`, `TRAVA_PROVAVEL`, `PRAZO_VENCIDO`, `VOLTAS_PELA_GUARDA`,
`CANCELADOS`, `ACORDADOS_PARADA`, `ACORDADOS_REBAIXAMENTO`, `DRENADOS`, `ERRO_NA_CARGA_DRENADA`,
`DRENO_FORA_DA_PRINCIPAL`, `ERRO_ANINHADO_LANCADO`, `ERRO_ANINHADO_ENGOLIDO`, `DEVOLVIDO_EM_CONSTRUCAO`,
`PUBLICACAO_POR_CIMA`, `CARGA_DURANTE_DESCARGA`, `SEM_ENTRADA`, `SEM_FINALLY_RESTANTES`, `ORIGINAL_DIRETO_FORA_DA_PRINCIPAL`
(rodada 3: corpo de `originalLoadChunk` sem involucro fora da principal, carga que a porta não tem como entregar, R14; com
amostra `FORA_DA_PRINCIPAL`), `ERRO_NOSSO`, `REBAIXAMENTOS`. **`PEDIDOS` = chamadas a `entrada`**, inclusive a reentrada da
principal no dreno: cada pedido entregue e drenado conta 2 (o de fora e o da principal em nome dele). Para "quantos pedidos
de fora", use `ENTREGUES` mais os `Executa` das exceções; a bateria conta os próprios pedidos para a dose.
`Executa` (um por carga que passou por "quem executa"): `PRINCIPAL`, `ES`, `GERENCIADOR`, `PARADA`, `CONTAR` ("seria
delegado"), `BOOT`, `RECUO`, `TRAVA`, `ENTREGUE` (um por pedido entregue que a principal executou, inclusive o que
lançou), `VOLTA_PRAZO`, `VOLTA_PARADA`, `VOLTA_REBAIXOU` (um por volta, inclusive a que achou o chunk no mapa na releitura e
não carregou; a `TRAVA` também), `CANCELADO`, `ANINHADO`, `MESMO_PEDIDO`, `ORFA_PROVAVEL`,
`ERRO_NOSSO` (`CORPO` não é contado). `CRUZADO` conta um por pedido cruzado (o involucro conta e marca; o começo do
corpo do mesmo pedido não conta de novo; o corpo sem involucro, como o `callStage2` do tick, conta ele mesmo). Mais `maiorEsperaNanos()`. Amostras de pilha (`amostras().de(tipo)`):
`ANINHADO`, `CRUZADO`, `PUBLICACAO_POR_CIMA`, `FORA_DA_PRINCIPAL`, `PRAZO_VENCIDO` (16 primeiras, depois 1 a cada 256).

Para a bateria grande, o invariante "cada carga uma vez e na thread certa" se confere no jogo falso (contar publicações
por coordenada e a thread que publicou), como faz `JogoFalso`; os contadores só explicam o porquê.

## 6. Ganchos de teste (`Portas.definirGancho`)

`GanchoTeste.em(ponto, mundo, x, z)`, sem trava nossa, na thread que passa: `DECIDIR` (começo de `entrada`, dentro da
proteção de erro: lançar aqui simula erro do nosso código), `ENFILEIROU` (antes de reler bandeira/modo), `VAI_DESISTIR`
(antes do CAS do prazo), `DESISTIU` (CAS do prazo vencido, antes de tirar da fila), `PEGOU` (principal venceu o CAS,
antes do jogo), `CONCLUIU` (antes de acordar quem espera), `VAI_VOLTAR` (antes da guarda do B), `VARREU_FILA` (a parada ou
o rebaixamento acabou de varrer a fila de um mundo; `x = z = 0`). Só `DECIDIR` pode lançar.
O teste `posseAtomica` usa `DESISTIU` e `VAI_DESISTIR` para forçar as duas ordens da corrida; `ordemEscritaVarredura`
usa `VARREU_FILA` para soltar uma thread presa entre a decisão e o `offer` logo depois da varredura (prova I12 sem sorte).
`voltaReleMapa` (rodada 3) usa `VAI_VOLTAR` para fazer a principal carregar X por inteiro antes de a thread que volta
seguir (prova I14 sem relógio); `paradaSegundaChamada` prende só a primeira chamada de `levantarParada` em `VARREU_FILA`.

## 7. Testes (`teste-nucleo-porta.bash`)

**Rede estática:** o script confere bytecode 65 e I1 no bytecode do núcleo (`javap -c -p -v`: nenhum `monitorenter`, nenhum
método `ACC_SYNCHRONIZED`, nenhum `java/util/concurrent/locks/` nem `Object.wait`). A marca de método foi posta na rodada 3:
método `synchronized` não gera `monitorenter`, e o grep antigo deixava passar `public synchronized int drenar()` (provado à
mão nas duas versões do grep). As JVMs dos testes rodam com `-Xmn16m` (geração nova pequena): pedir os
sincronizadores ao `ThreadMXBean` passeia pelo heap inteiro, e com a geração nova padrão cada pedido chegou a 100 ms no fim
de uma carga grande (medido: 10 a 110 ms com heap padrão; 1 a 5 ms com `-Xmn16m`; uma carga de 250 mil pedidos caiu de
120 s para 27 s).

**`TesteNucleoPorta` (80 checagens, com `JogoFalso` e `TesteRevisao`):** HOrfa2 1 a 4 (cada um em todos os modos quando
cabe); os 4 caminhos normais e o de CW nunca vistos como aninhados; aninhado contra "sem finally"; órfã "sem finally"
trocada; HPrazo2 1 a 4 (A10 com monitor, tick longo, prazo com a fase aberta, principal em `Future.get`); recuo; posse
atômica nas duas ordens; parada; parada e rebaixamento caindo entre a decisão e o `offer`; rebaixamento; cancelamento antes
e durante (pedido assíncrono); exceções (a) e (b); boot; cruzado; 3 erros nossos; carga curta (4 threads x 400); `TravaPorMX`; sem A10 a trava
provável é acusada (resíduo do risco 15: deixa duas threads daemon presas, por isso roda por último); nenhuma trava nossa ao
chamar o jogo nem o `Diario`.
Rodada 2 (`TesteRevisao`, um por achado da revisão ou mutação que sobrevivia): dreno com fim (pedido enfileirado dentro do
`PEGOU` fica para o próximo dreno); órfã provável não espera; "sem finally" só conta pelo `entrada` com a pilha não vazia e
pelo começo do corpo (todos os modos); ordem escrita/varredura da parada e do rebaixamento (determinístico, gancho
`VARREU_FILA`); interrupção na espera (`NA_FILA` e `EM_EXECUCAO`); parada com dois mundos; janela de 1 minuto dos 3 erros;
só o dono escreve na entrada; `objetoMontado(x, z, null)` limpa; cruzado conta uma vez; marca de cruzado não esconde
aninhado; `ENTREGUE` conta a carga drenada que lançou.
Rodada 3 (segunda revisão de concorrência): a volta relê o mapa, 12 casos (prazo, parada, rebaixamento e A10, cada um em
`CPS.loadChunk` com o chunk no disco, na geração e em `CW.loadChunk`; a principal carrega X por inteiro no `VAI_VOLTAR`, sem
relógio; na geração o próprio `originalLoadChunk` já relê, então só os 8 outros pegam a mutação); marca de cruzado + corpo
`ORIGINAL` com aninhado verdadeiro (3 modos); segunda chamada de `levantarParada` só volta depois de varrer tudo; o registro
não troca a entrada `PRONTO` de outra thread (corpo e involucro); `cancelar` não larga pedido síncrono e o pedido assíncrono
de thread de fora é entregue; a carga por `originalLoadChunk` direto fora da principal conta.

**`BateriaPorta`** (mundo falso, roda depois do `TesteNucleoPorta`). Modo rápido (o do `test.sh`): 50 mil pedidos por
configuração (PRINCIPAL com 1, 2, 4 e 8 threads de fora; CORRIGIR com 4 e 8; CONTAR com 4; PRINCIPAL com A10) e os cenários
de cruzado em massa, prazo com tick longo, recuo (as mesmas threads pagam o prazo, ficam em recuo e, vencido o recuo,
voltam a entregar), fila da parada e do rebaixamento (rodada 3: metade dos chunks no disco, e uma thread de E/S carrega 1
de cada 3 por inteiro durante a espera; quem volta tem de receber o objeto do mapa, sem segunda publicação), parada e
rebaixamento no meio da carga (com a fase falsa do B aberta
na hora da bandeira em metade das rodadas: a checagem "nunca com a fase aberta" exige que alguma volta tenha esperado a
fase), martelada (1500 mundos varridos), depois do pegar, remoção condicional e cancelamento (rodada 3: metade das threads
com pedido assíncrono, o único que `cancelar` larga, e metade síncrono, que nunca pode ser cancelado; o "durante" usa
pedido assíncrono, senão seria vazio). A dose da carga conta os pedidos da própria bateria (o `PEDIDOS` do núcleo conta
também a reentrada do dreno; na rodada 2 "10⁶" eram ~600 mil pedidos de fora). Na carga, "uma chamada de
`drenar()` nunca executa mais pedidos do que threads que podem entregar". O vigia é rearmado a cada rodada (a dose cheia só
tem mais rodadas, não rodadas mais longas). Cada cenário imprime o tempo.
Dose cheia, à mão: `bash <workspace>/src/test/j21/teste-nucleo-porta.bash <workspace> --completo` (10⁶ pedidos da
bateria por configuração, `fator` 20 nos outros cenários, uma JVM por grupo: `carga`; `cruzado,prazo,recuo,fila`; `corrida`;
`pegar,remocao,cancela`). Tempo medido (2026-12-07, rodada 3, máquina de 4 núcleos sozinha): 1091 s no total, 80 + 278
checagens; carga 193 s (as 8 configurações, agora com 10⁶ pedidos de verdade: PRINCIPAL T=1 sozinha 85 s),
cruzado/prazo/recuo/fila 25 s, corrida 849 s (martelada da parada 398 s, do rebaixamento 436 s; na rodada 2 foram 181 s e,
na conta do revisor, a corrida inteira 703 s: esse cenário varia muito de uma vez para outra), pegar/remoção/cancelamento
14 s. O rápido leva ~95 s (91 s dentro do `test.sh`). Só um grupo:
`BateriaPorta --so=...` (classes em `$HOSHIE_SAIDA/nucleo`).

**Mutações:** `python3 <workspace>/src/test/j21/mutacoes-porta.py <workspace>` (58 defeitos, todos pegos em 2026-12-07,
rodada 3, em duas metades ao mesmo tempo: 2590 s e 1671 s. Os 8 novos: `volta_sem_releitura` (pego pelos dois testes),
`corpo_original_ignora_marca_cruzado`, `saida_marca_esquece_entrada_do_corpo`, `parada_segunda_chamada_volta_na_hora`,
`y11_publicar_troca_de_outra_thread`, `original_direto_nao_contado` (só o `TesteNucleoPorta`, determinístico),
`y31_drenar_synchronized` e `cancelar_cancela_sincrono` (os dois testes; o `y31` também é pego pela rede estática do
script, que o `mutacoes-porta.py` não roda). Um
deles, `lock_segurado_no_dreno`, põe um `ReentrantLock` no dreno e prova que a amostra de 1 em 16 dos sincronizadores
ainda pega: a carga da bateria acusou com 1 conferência em 1024 publicações; lento, não roda no `test.sh`;
`--ensaio` só aplica e compila cada um, para conferir a tabela depois de mexer no núcleo; `--so-nucleo`/`--so-bateria`).
Dá para rodar em duas metades ao mesmo tempo, passando metade dos nomes a cada uma, com `HOSHIE_SAIDA` diferentes.

O cenário 1b do HPrazo2 (`ReentrantLock`) não virou teste (travaria de propósito): no lugar dele, o teste "sem A10" prova
que a trava provável é acusada com as pilhas.

## 8. Pontos em aberto (para o `revisor-concorrencia` e o coordenador)

- **Texto proposto para a `docs/13` §3.2 (emenda à decisão 58a; o coordenador decide e registra, este passo não mexe na
  `docs/13` nem no `PROGRESSO.md`):** *"Exceção do aninhado sem pilha (passo 4): pedido contra a própria entrada 'sem
  finally' com a pilha da thread vazia (órfã provável, §3.4) carrega na própria thread, sem entregar nem esperar, em todo
  modo, e conta `ORFA_PROVAVEL`. Motivo: pode ser um aninhado verdadeiro (mod chamando `originalLoadChunk` direto) e o
  aninhado nunca espera. Não cria espera nova; é como hoje; a thread acabou de passar pela guarda do B no começo de
  `CPS.loadChunk`."* A segunda revisão de concorrência recomendou manter.
- **Guarda do B fora das voltas:** no caminho de CW (que não tem guarda do B própria, §3.3) e nos casos órfã provável,
  recuo, boot, `contar` e parada, a thread de fora carrega sem passar pela guarda do B, como hoje (o núcleo só chama
  `GuardaB.passar()` nas voltas: prazo, parada, rebaixamento, A10). O passo 6 decide se o involucro de CW chama a guarda
  sempre (a guarda real anota a hora da escrita de fora, §3.3).
- **`cancelar` só larga pedido assíncrono (rodada 3):** estreita a frase da §3.3 ("pedido já entregue e ainda não começado
  pode ser cancelado") para o pedido assíncrono, que é o único que `dropQueuedChunkLoad` larga. Decisão para o coordenador.

- **Órfã provável carrega fora da principal (decisão do coordenador).** Pedido contra a própria entrada "sem finally" com
  a pilha vazia não dá para distinguir de um aninhado verdadeiro (mod que chama `originalLoadChunk` direto e cuja geração
  pede o mesmo chunk, como o Galacticraft `BlockVec3.getTileEntityForce`; ou o ramo `null` da CIP no tick). Antes ela
  entregava e esperava a principal (até o prazo; 717 ms na sonda do revisor), contra I5. Agora carrega na própria thread
  (`Executa.ORFA_PROVAVEL`), sem a guarda do B (não houve espera), em todo modo. No modo `principal` isso é uma carga de
  thread de fora fora da principal que **não está na lista da §3.2 nem na decisão 58a**: só acontece nesse caso raro, e a
  alternativa é a thread esperar (talvez a si mesma, pela principal) com prazo. O plano manda trocar a entrada e contar;
  não diz quem executa. Se o coordenador preferir, a outra saída é entregar com prazo curto (volta a ferir I5).
- **Aninhado verdadeiro com a pilha vazia conta como órfã** (§3.4: com a pilha vazia é "órfã provável"): `ORFA_PROVAVEL`
  sobe em vez de `ANINHADO_SEM_FINALLY`, a entrada de fora é trocada pela do pedido de dentro e, quando a de dentro sai, o
  "vai publicar" e o "pronto" de fora não acham entrada (`SEM_ENTRADA` sobe 2). A carga de dentro roda como hoje (a etapa
  roda duas vezes, como no `contar`). Por desenho; o passo 5 vê os números reais.
- **`objetoMontado(x, z, null)`**: o gancho do passo 5 em `safeLoadChunk` tem de limpar o objeto quando a leitura falha
  (§2). O núcleo não tem como saber que a geração começou.
- **Volta pela guarda do B:** o núcleo chama `GuardaB.passar()`, registra X e devolve `EXECUTAR` com `releiaMapa()`; o
  involucro relê o mapa (§2). A §3.3 descreve, nos caminhos de CPS, a volta pelo começo de `CPS.loadChunk` com uma marca
  por thread; esta API chega ao mesmo efeito (guarda, depois o mapa de novo) sem a marca "já voltei". O passo 6 confere a
  forma real da guarda, com o `revisor-concorrencia`. Resíduo por desenho: uma carga de X que **começa** depois de a thread
  registrar X é cruzado (as duas carregam e contam; o passo 7 trata).
- **Pedido assíncrono de thread de fora:** `entrada(x, z, false)` de uma thread de fora no `principal` entra na regra
  normal: é entregue, espera (hoje ela voltaria na hora, com `null`), e o dreno carrega de forma síncrona
  (`CargaNaPrincipal.carregar`); quem pediu recebe o objeto. O `Pedido` guarda `sincrona` (para o `cancelar`), não o
  `Runnable`. O plano não diz se ela deve esperar; teste `pedidoAssincronoDeFora` (rodada 3) prova o caminho de hoje do núcleo.
- **Além da lista da linha "| 4 |":** as ações do `corrigir` no aninhado (`DEVOLVER`, `ErroAninhado` e a marca conferida
  no "vai publicar"), `objetoMontado`, `Lugar.CW` e `descarregando`/`fora`. Entraram porque os cenários 3 e 4 do HOrfa2
  (que a linha manda virar teste) exigem o `DEVOLVER` e o `Error`, e porque o tipo do registro (estados e marca "erro
  aninhado") é da linha. Recusar publicação por cima continua para o passo 7.
- `drenar()` apanha `Throwable` da carga na principal e o relança na thread que pediu; a principal segue drenando.
- Uma thread de fora que já está carregando (exceção, volta, recuo, A10) e pede outro chunk na cascata entra na regra
  normal e pode entregar e esperar a principal (com prazo enquanto `NA_FILA`). Não há espera da principal por ela pela
  porta; resíduo só se a principal a esperar por fora (o prazo cobre).
- Entrada "sem finally" de outra thread que ficou órfã segura a coordenada: os pedidos seguintes de outras threads a
  veem como cruzado (só contam) até a dona pedir de novo ou o `pronto` dela. O plano manda só contar (§4).
- A espera usa `System.nanoTime` (tempo real); o `Relogio` só vale para recuo e janela de erros.
- `cancelar`, `acordarFila` e o `fila.size()` do começo do dreno percorrem a fila (O(n)); a fila tem no máximo um pedido
  por thread de fora.

## Passo 5: o que o núcleo ganhou

- `PortaMundo.entrada(x, z, sincrona, runnable)` guarda o `Runnable` do pedido; `cancelar(x, z, runnable)` só larga o pedido assíncrono com o mesmo `Runnable` (36g).
- `Portas.removerMundo(mundo)`: tira o mundo da lista e rebaixa o modo para contar; chamado pelo evento de descarga do mundo (a lista não cresce com mundos descarregados).
- `PontePortaImpl` implementa a fachada `hoshiestar.ponte21.PortaPonte` (bytecode 52, carregada por nome por `GanchosPorta`), traduz `Bilhete` em `Ticket` e responde `hoshie porta estado|pilhas|quem`.
