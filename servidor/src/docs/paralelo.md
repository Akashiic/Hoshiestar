# Paralelo (Degrau B): fase paralela sincronizada com barreira

Estado deste documento: **primeira entrega** (`docs/09-plano-degrau-b.md`, passos 1 a 7 e o complemento 7b; o passo 8,
funil, nao foi feito: decisao 39a), atualizada para o codigo congelado do passo 9 (fork `faeeae17`: correcao do I1 da revisao
final e a conferencia das fotos visivel, secao 10.12). A **secao 0** resume o recurso para quem vai liga-lo; as secoes 1 a 10 sao a referencia
de cada passo; a **secao 11** traz o resultado da onda 1 no modpack. Os testes 6 a 8 do plano (sem regressao, ganho e
24 h, passo 9) ja rodaram no jar final `e96ae8ad...27c5`: o resultado esta no relatorio do Degrau B
(`docs/10-relatorio-degrau-b.md` do repositorio do projeto; DIAGNOSTICO D-82 e D-83), e esta doc nao repete os numeros. O jar foi
reconstruido do zero em 2026-12-05 (clone do GitHub no commit de `servidor/UPSTREAM`, os 37 patches de `servidor/patches`):
as classes saem iguais byte a byte; o sha256 muda so pela hora do build gravada no `binpatches.pack.lzma` (relatorio, secao 7). Tudo foi exercitado so em copia de teste, com carga sintetica. Com tudo
no padrao (`paralelo.ligado: false`) o servidor se comporta como antes.

Partes: os pre-requisitos sem fase (as chaves do `hoshiestar.yml`, as recusas de boot, o comando `hoshie paralelo` e a
correcao do lado do FML), o **nucleo de concorrencia sem Minecraft** (secao 6), as ferramentas de teste (secao 7), o
**modo `sombra`** (secao 8: classificacao das regioes, guardas que so contam, invariantes, coleta dos fatos do jogo no
boot), o **modo `sombra_ordenada`** (secao 9: lotes, adiados e juncao, rodados pela thread do servidor sozinha) e o **modo
`paralelo`** (secao 10: threads de regiao ticam os lotes; guardas em modo ativo; regra de parada).

Termos: *thread* = uma linha de execucao do programa; *thread do servidor* = a que roda o laco de ticks; *tile* = bloco
com logica propria (bau, mesa de encantamento); *regiao* = grupo de chunks vizinhos que o orcamento (Degrau A) mede junto;
*sombra* = modo em que tudo roda em serie e so se conta o que seria ilegal na fase paralela.

## 0. Primeira entrega (leia isto primeiro)

### 0.1 O que faz

Hoje a thread do servidor tica os tiles de um mundo um por um, no laco de tiles do `World.updateEntities`. Com o recurso
ligado, num trecho desse laco (a **fase paralela**), algumas **threads de regiao** ticam ao mesmo tempo os tiles de
regioes inteiras que passam em todas as condicoes daquele tick (regioes **elegiveis**), cada regiao inteira numa thread so
(um **lote**, na ordem original); a thread do servidor espera todas acabarem (a **barreira**). O que um tile nao pode fazer
fora da thread do servidor e **adiado** (eventos de bloco, ticks agendados, avisos ao cliente: aplicados logo depois, na
**juncao**, em serie) ou **delegado** (a thread do servidor roda a operacao no lugar dele e isso conta como violacao). Todo
o resto do tick (entidades, jogadores, ticks de bloco, tiles de regiao nao elegivel, outros mundos) roda em serie como antes.

O objetivo desta entrega e **provar a maquina** (barreira, dono de cada regiao, adiados, deteccao, parada), **nao acelerar
o servidor** (secao 0.7).

### 0.2 Onda 1: o que pode rodar na fase

So tres classes vanilla: **mesa de encantamento** (`mesa`), **bau e bau-armadilha** (`bau`) e **bau de ender**
(`bau_ender`). O funil ficou fora (D-64; o passo 8 do plano nao foi feito). Detalhes que importam:

- Bau aberto (alguem usando, ou a tampa ainda nao fechou) deixa a **regiao inteira** em serie naquele tick; ela volta
  quando o bau fecha (secao 11).
- Uma regiao so e elegivel se **todos** os tiles validos dela na lista de tiles do mundo (`loadedTileEntityList`, os que
  ticam) forem de classe liberada (um tile de mod, um spawner ou uma fornalha ja derruba a regiao inteira), nenhum aparecer
  duas vezes, os 3x3 chunks em volta de cada um estiverem carregados e forem da mesma regiao, os baus estiverem fechados e
  com tile em cada vizinho bau, e a regiao nao estiver em corte pelo orcamento nem suspensa (secao 8.2,
  `Classificador`; `hoshie paralelo motivos` diz o motivo mais comum).
- A mesa so entra com a trava de SHA-256 do jar do MysteriumLib (AM2.5-LTS) que foi revisado (D-71). Jar de terceiros com
  SHA diferente tira **so a classe afetada** da lista, com aviso (nao e recusa).

### 0.3 Como ligar

Tudo e lido **so no boot**. Pre-requisitos, na secao de cada recurso do `hoshiestar.yml`:

| Recurso | Precisa de | Por que |
|---|---|---|
| `orcamento` (Degrau A) | `ligado: true` (o modo `medir` basta) | o mapa de regioes e a conta de cada regiao vem dele |
| `parada` | `ligado: true` para `sombra_ordenada` e `paralelo` | sem ela o SIGTERM salva o mundo com a fase aberta |
| `chunkmap` | `cache4Seguro: true` para `paralelo` | correcao H01 do cache de 4 chunks (sem ela, duas threads gravando o cache deixam chunk descarregado vivo) |

Depois, na secao `paralelo:` (a ultima do arquivo; tabela completa na secao 1): `ligado: true`, `modo` (comecar por
`sombra`), `dimensao` (uma so; o padrao e 0), `threads` (padrao 3), `classes: mesa,bau,bau_ender` (vazio = fase vazia: a
maquina roda sem tile nenhum), `ao_falhar` e `ao_violar` (padrao `parar`). Ordem sugerida: `sombra` por um tempo, depois
`sombra_ordenada`, depois `paralelo`, olhando em cada um se os contadores do `hoshie paralelo estado` ficam em zero.

**Recusas.** Se algo impede, o recurso **nao liga** (fica como o original), o motivo sai no log do boot, o `hoshie status`
diz `paralelo: RECUSADO` e `hoshie paralelo motivos` lista os motivos. Recusa, em resumo (lista completa e ordem na secao
2): valor fora da faixa; orcamento desligado; `sombra_ordenada`/`paralelo` sem `parada.ligado: true`; `paralelo` sem
`chunkmap.cache4Seguro: true`; fato do jogo nao lido no boot; dimensao inexistente; classe fora da lista; `world.rand`
trocado por mod (BugTorched); distancia de simulacao do hodgepodge ligada; hodgepodge `preventChunkLoadingFromBlockUpdates`
ligado; observador nao revisado no `ChunkRequestEvent` ou watcher nao revisado no `TileUpdateEvent` do DragonAPI; firewall
sem `allowTileEntityTick`; transformador ou injecao sem veredito do passo 0.

### 0.4 Modos

| Modo | O que roda | Para que |
|---|---|---|
| `sombra` | tudo em serie, como hoje; o recurso so classifica as regioes e as guardas so contam o que seria ilegal | ver quantas regioes seriam elegiveis e se algo seria ilegal, sem risco (secao 8) |
| `sombra_ordenada` | a thread do servidor monta os lotes e tica cada um no fim do laco, com adiados e juncao; nenhuma outra thread | provar a ordem nova e os adiados sem concorrencia (secao 9) |
| `paralelo` | as threads de regiao ticam os lotes na fase; a thread do servidor espera e atende os pedidos delegados | a maquina inteira (secao 10) |

- `ao_falhar` (excecao num tile de lote) e `ao_violar` (pedido delegado, dono errado, invariante quebrado): `parar` (padrao:
  crash-report e parada que salva) ou `rebaixar` (a dimensao fica em serie ate o proximo boot; o log diz o motivo e qual
  tile ou regiao, mas **nao** o conteudo do tile). Depois de uma falha ou violacao, conferir os itens da regiao antes de religar o paralelo.
- **Sinais** (risco sem dano, como espera da barreira acima do aviso ou thread de E/S de chunks numa guarda): a dimensao fica
  em `sombra` por `sinal_ticks`, com o motivo no `estado`. Depois do boot, `aquecimento_ticks` em `sombra` antes da primeira fase.
- **Troca de modo com o servidor ligado nao existe**: `hoshie paralelo modo <m>` so responde que vale o do `hoshiestar.yml`
  ate o proximo boot.

### 0.5 O que acontece na parada

| Como para | O que acontece |
|---|---|
| `stop` no console, ou crash | a thread do servidor nunca esta no meio da fase quando para: a fase do tick termina antes, e o mundo e salvo como hoje |
| SIGTERM com `parada.ligado: true` | o gancho de desligamento pede a parada e espera o laco: o tick termina com a fase inteira, depois salva |
| Outra thread chama a parada com a fase rodando (o gancho desistiu de esperar o laco; o vigia do Spigot) | **fase abortada**: nenhum tile novo comeca, os pedidos pendentes sao atendidos, espera as threads de regiao ate **10 s** (fixo, conta dentro de `parada.espera_salvar_segundos`), salva. Se alguma ficou no meio de um tile, o log e a saida de erro dizem "CONSERVACAO SUSPEITA so nestas regioes", com o tile |
| Vigia do Spigot com script de reinicio | a mesma regra e chamada **antes** de os jogadores serem expulsos (senao a expulsao esperava o tile preso) |

Depois de uma parada com regiao suspeita, conferir os itens dessas regioes antes de religar o paralelo. Detalhes na secao 10.5.

### 0.6 Comandos `hoshie`

- `hoshie paralelo` ou `hoshie paralelo estado`: ligado/recusado, modo configurado e efetivo (e o motivo), classes
  efetivas, regioes elegiveis de quantas tem tile, tiles na fase de quantos validos, tempo da classificacao, tempo da fase
  (lotes e juncao), espera da thread do servidor na barreira, e todos os contadores (guardas, pedidos delegados, portao,
  falhas, invariantes, despejos, fases abortadas, o que a ultima parada achou). No modo `paralelo`, uma linha diz quantas
  fases nao compararam as fotos dos invariantes (secao 10.12): `fotos dos invariantes: fases sem conferencia N; diferencas
  descontadas N; escritas de fora (hora anotada) N`.
- `hoshie paralelo motivos [n]`: motivos de recusa do boot e motivos de regiao nao elegivel, mais comuns primeiro, com uma
  posicao de exemplo (nunca nome de jogador). Limite: junta numa linha regioes com o mesmo motivo.
- `hoshie paralelo modo [m]`: so mostra o modo (secao 0.4).
- `hoshie regioes` e `hoshie regioes <id>` (orcamento): a conta de cada regiao; o tempo de cada lote entra na conta da
  regiao dele.
- So com `-Dhoshiestar.paralelo.teste=true` (nunca em producao): `congelar [tick]` e `injetar quebrar|erro|erro_serie|
  escrever|carregar|dormir <ms>|prender <ms>` (secoes 7.1, 9.7 e 10.7).
- O jogo nao lista quais regioes formaram lote (so os totais).

### 0.7 Limites honestos

- **Ganho em producao perto de zero.** No perfil de producao, os tiles das classes vanilla somam 0,08% da thread do
  servidor (bau 0,02%; mesa e bau de ender ~0; levantamento do Folia, secao 6). Com tiles tao baratos, entregar o lote a
  outra thread custa mais do que tica-lo: no modpack de teste, a fase com 4 lotes da onda 1 custou 0,45 a 0,58 ms por tick,
  contra 0,11 ms do mesmo trabalho em `sombra_ordenada` (D-79; carga sintetica). Ligar o modo `paralelo` em producao hoje
  so acrescenta custo.
- **Regioes elegiveis devem ser raras na producao (nao medido).** As masmorras da camada funda do AkashicBellow (spawner e
  bau em y negativo, criados quando o chunk carrega) e a fenda do DimDoors (recriada pelo `RiftRegenerator`) deixam a regiao
  inelegivel; com jogadores e bases de mod espalhados, devem sobrar poucas ou nenhuma (D-79, D-81).
- **Duas threads rodando codigo de tile ao mesmo tempo nao foi mostrado no modpack.** Houve 2 ou mais lotes por tick
  (ate 4) e o JFR amostrou ate 3 threads de regiao na fase ao mesmo tempo, mas quase sempre na espera de teste de 20 ms: o
  tile da onda 1 custa microssegundos e a amostragem nao pega (D-79). A concorrencia dentro de codigo de jogo so foi
  exercitada nos testes isolados.
- **A conferencia das fotos fica cega 1 s depois de cada escrita de thread de fora** (decisao 48, secao 10.12). Uma thread
  que nao e a do servidor (plugin, rede) e passa por uma guarda de escrita anota a hora; a fase que comeca menos de 1 s
  depois nao compara as fotos dos invariantes, entao uma lista do mundo mexida por um tile sem passar por guarda nao vira
  violacao nessa fase. Aparece no `hoshie paralelo estado` (fases sem conferencia, diferencas descontadas, escritas de fora)
  e numa linha de aviso no log (no maximo uma por minuto). Escritas de fora a cada menos de 1 s desligam a conferencia na
  pratica.
- **Escrita de fora parada mais de 1 s entre a guarda e a lista ainda da violacao falsa** (m-B; tambem m-D): o servidor para
  por "invariante da fase quebrado" (parada limpa, nada perdido), ou rebaixa com `ao_violar: rebaixar`.
- Uma dimensao so. Entidades, jogadores, ticks de bloco, tiles de mod e carga de chunk ficam fora da fase.
- Desvios aceitos e menores abertos: secao 10.11 (entre eles o N2, que tem de ser fechado antes de liberar classe que
  segure trava, e o m5, que pede veredito antes de liberar classe que chegue nos metodos com codigo de terceiros antes das
  guardas). A contagem de marcadores por regiao a cada tick (plano, secoes 3 e 12.2) nao existe (decisao 47).
- Testes 6 a 8 do plano (sem regressao, ganho e 24 h): feitos no jar final; 6 aceito com desvio, 7 com a meta de maquina
  cumprida e ganho nenhum na carga do modpack, 8 com 24,03 h somadas em blocos no mesmo mundo, cumprido com ressalvas, a
  confirmar (6,06 h das 24,03 h vem de 2 blocos que a ferramenta marcou "falhou" e o coordenador aceitou: erro de medicao
  de heap e falso positivo do detector; nenhuma JVM viva por 24 h; depois das 2 primeiras horas nenhuma quantidade medida
  mudou, entao a conservacao foi vista num mundo quase parado; a sobreposicao de tiles no JFR, pendencia 22g, segue nao
  demonstrada). Lista completa das ressalvas, detalhes e fontes: secao 6.6 de `docs/10-relatorio-degrau-b.md`
  (repositorio do projeto).

### 0.8 O que precisa ser liberado para haver ganho

Estimativas do levantamento do Folia (secao 6, perfil de producao de 84,2 ms por tick; **estimativa, nao medida**):

1. **Tiles de mod**, um a um, com o mesmo protocolo desta entrega (veredito do passo 0 para cada trecho de terceiros, trava
   de SHA-256, `sombra`, `sombra_ordenada`, `paralelo`). Os maiores sem estado global no perfil: Gendustry 2,65% da thread,
   transfer nodes do ExtraUtils 2,03%, MFR 1,30%, base do DragonAPI (RotaryCraft/ChromatiCraft) 1,16%, Cloche do IE 0,69%,
   Thermal Assembler 0,30%. Todos os "sem estado global" juntos dariam ~13 ms de 84 em paralelo (de ~84 para ~75 ms com 3
   threads). O Mekanism (11%) tem estado global e so entra com modulo proprio.
2. **Entidades que nao sao jogador**, com os ouvintes de `LivingUpdateEvent` liberados (AM2, Netherlicious, Aether e
   outros): de ~75 para ~65 ms na estimativa.
3. **Regioes elegiveis de verdade**: liberar (ou tratar) os tiles que derrubam as regioes na producao, a comecar pelos das
   masmorras fundas do AkashicBellow e pela fenda do DimDoors; senao nenhuma regiao entra na fase.
4. Antes de liberar classe que segure trava: fechar o N2; classe que chegue nos metodos do m5: veredito; classe que mova
   item na fase (o funil, por exemplo): os marcadores por regiao (decisao 47) e os vereditos que seguraram o funil (D-64;
   e ChestShop, WorldGuard e GriefPreventionPlus ouvem os eventos dele, o que deixa a regiao inelegivel na producao).
5. Nenhum degrau resolve sozinho: mesmo com tudo isso, sem o Degrau 0 o tick fica acima de 50 ms na estimativa.

## 1. Chaves (secao `paralelo:` do `hoshiestar.yml`, ultima do arquivo)

| Chave | Padrao | Faixa / valores | O que e |
|---|---|---|---|
| `ligado` | `false` | true/false | Interruptor. `false` = comportamento original; nenhum gancho roda. Lido so no boot. |
| `modo` | `sombra` | `sombra`, `sombra_ordenada`, `paralelo` | Os tres modos do plano (secao 2). Os dois ultimos exigem `parada.ligado: true`; `paralelo` exige tambem `chunkmap.cache4Seguro: true`. |
| `dimensao` | `0` | um numero | Uma dimensao so. Tem de existir. |
| `threads` | `3` | 1 a 6 | Threads de regiao (a thread do servidor nao pega lote). |
| `classes` | vazio | `mesa`, `bau`, `bau_ender`, separadas por virgula | Vazio = fase vazia. `funil` so entra com o passo 8 do plano (onda 2, condicional). |
| `ao_falhar` | `parar` | `parar`, `rebaixar` | Excecao num tile de regiao. |
| `ao_violar` | `parar` | `parar`, `rebaixar` | Violacao de dono ou invariante quebrado. |
| `leitura_amostra` | `64` | 0 a 1000000 | Em paralelo, confere 1 a cada N leituras (0 = nao confere). |
| `aviso_espera_s` | `5` | 1 a 3600 | Fatia da espera (so avisa; nunca libera). |
| `sinal_ticks` | `1200` | 0 a 1728000 | Ticks em sombra depois de um sinal. |
| `aquecimento_ticks` | `600` | 0 a 1728000 | Ticks em sombra depois do boot, antes de abrir a fase. |

Os padroes e os valores aceitos de `modo`, `ao_falhar` e `ao_violar`, `threads` e `classes` sao os da secao 10 do plano.
**As faixas de `leitura_amostra`, `aviso_espera_s`, `sinal_ticks` e `aquecimento_ticks` o plano nao fixa**: sao decisao do
passo 1 (limite de 1728000 ticks = 24 horas), registrada em `PROGRESSO.md`.

Leitura do arquivo: a regra e a de todo o `hoshiestar.yml` (ver `HoshiestarConfig`). Valor de tipo errado (texto onde se
espera numero ou true/false) usa o padrao e sai aviso no log; chave desconhecida e secao no formato errado idem; o arquivo
nao e regravado. Valor de numero ou de texto **fora da faixa** nao vira padrao em silencio: vira motivo de recusa (abaixo) e
o recurso fica desligado.

## 2. Recusas de boot

Funcao pura `hoshiestar.paralelo.Recusas.avaliar(ligado, parametros, fatos)`: devolve a lista de motivos (um texto cada, em
ordem fixa; vazia = nada impede). Com `ligado: false` devolve sempre vazia. Motivos, na ordem:

1. valor fora da faixa em alguma chave `paralelo.*`;
2. **orcamento desligado** (`orcamento.ligado: false`; o modo `medir` basta);
3. `modo` `sombra_ordenada` ou `paralelo` com `parada.ligado: false` (sem a parada, o SIGTERM salva o mundo com a fase
   aberta; plano, secao 7, regra 1);
4. `modo: paralelo` com `chunkmap.cache4Seguro: false` (correcao H01 do cache de 4 chunks; **recusa acrescentada por este
   passo**, derivada da secao 4 do plano e do texto da chave `cache4Seguro`: sem ela duas threads gravando o cache deixam
   chunk descarregado vivo). Em `sombra` e `sombra_ordenada` so a thread do servidor roda, entao nao se exige;
5. **fatos do jogo ainda nao conferidos** (`Fatos.jogoConferido` falso, o valor inicial; **recusa acrescentada na correcao do
   passo 1**, achado da revisao): ninguem coletou no servidor os fatos dos itens 6 e 8 a 12. Vale em todos os modos. Com
   `jogoConferido` verdadeiro e a lista de dimensoes nula, a recusa e "lista de dimensoes nao informada";
6. dimensao inexistente;
7. classe fora da lista liberada;
8. `world.rand` trocado por mod (BugTorched `replaceRandomInWorld`);
9. distancia de simulacao do hodgepodge ligada (`addSimulationDistance_WIP`);
10. observador do `ChunkRequestEvent` do DragonAPI nao revisado no passo 0;
11. firewall presente sem o metodo `allowTileEntityTick` alcancavel;
12. transformador ou injecao da rede sem veredito do passo 0.

**Estado inicial: recusado.** Antes de o registro do paralelo rodar, a lista de motivos ja nasce com um motivo
("recusas do boot nao avaliadas: o registro do paralelo nao rodou") e `Paralelo.aceito()` e falso. O registro troca essa
lista pela que `Recusas.avaliar` devolve. Motivo: o paralelo e o ultimo do `Catalogo`, e todos os registros rodam num `try`
so (`Inicio.coremod`); um erro num recurso anterior faria o registro do paralelo nunca rodar, e com a lista nascendo vazia o
recurso ficaria "aceito" com o config ligado e nenhuma recusa avaliada (achado da revisao do passo 1). Nesse caso o recurso
tambem nao aparece no `hoshie status` (o erro do catalogo sai no log do boot).

**Passo 3 (decisao 39c e 39d):** recusas novas, na ordem, depois do item 4: `modo` `paralelo`
**ainda nao implementado** neste jar (no passo 3 valia tambem para `sombra_ordenada`; o passo 4 tirou); cada **fato do jogo nao lido** no boot; hodgepodge `preventChunkLoadingFromBlockUpdates`
ligado; watcher do `TileUpdateEvent` do DragonAPI fora de {`EMPTileWatcher`}. **A coleta dos fatos do jogo existe**
(secao 8.4): roda no servidor pronto ("Done"), antes do resumo do boot, e troca os motivos pelo resultado de
`Recusas.avaliar` com os fatos coletados. Ate ela rodar, o motivo do item 5 recusa (fail-closed). "Jar de terceiros com
SHA diferente tira so a classe afetada" (secao 10) nao e recusa: a classe sai da lista efetiva, com aviso.

## 3. Comando `hoshie paralelo`

Esqueleto: so informa. Console, RCON e operador de nivel 4, como o resto do `hoshie`.

- `hoshie paralelo` ou `hoshie paralelo estado`: ligado/desligado, modo configurado e efetivo, valores das chaves, classes
  efetivas e tiradas por trava; com o recurso aceito, do ultimo tick: regioes elegiveis de quantas tem tile, tiles no
  contexto da fase de quantos validos, lotes sujos; tempo da classificacao (media e pior); invariantes quebrados; e os
  contadores das guardas por operacao e resultado (secao 8.2). No modo `paralelo`, os numeros da fase (secao 10.8);
- `hoshie paralelo motivos [n]`: os motivos de recusa do boot (ate `n`) e os motivos de inelegibilidade de regiao, somados
  por tick, mais comuns primeiro, com uma posicao de exemplo (nunca nome de jogador);
- `hoshie paralelo modo [m]`: sem argumento mostra o modo; com argumento valida o nome e responde que mudar o modo em
  execucao ainda nao esta implementado (nada muda). A regra "so para modo mais seguro" entra com a fase.

- `hoshie paralelo congelar [tick]`: **so com `-Dhoshiestar.paralelo.teste=true`** (passo 2; secao 7 abaixo). Sem a
  propriedade o subcomando nao existe (cai no uso) e a ajuda nao o cita.
- `hoshie paralelo injetar quebrar [x y z]`: idem, so com a propriedade (passo 4; secao 9.7);
- `hoshie paralelo injetar erro | erro_serie | escrever | carregar | dormir <ms> | prender <ms>`: idem (passo 6; secao 10.7).

`hoshie status` e o resumo do boot dizem `paralelo: RECUSADO` (e nao "ligado") quando o recurso esta ligado no config e
recusado (achado menor do passo 1, corrigido no passo 3 com `Recursos.Estado.recusado()`). Linha de estado:
`desligado`, `ligado no config, mas RECUSADO no boot (...)` ou `ligado no config, modo sombra, sem recusa; classes
efetivas [...]`.

## 4. `getEffectiveSide` (item S30 da secao 4 do plano)

Patch em `cpw.mods.fml.common.FMLCommonHandler.getEffectiveSide()` (`patches/cpw/mods/fml/common/FMLCommonHandler.java.patch`,
marcado `// Hoshiestar`). O original devolve `Side.SERVER` so se o **nome** da thread for `Server thread`; qualquer outra
thread (inclusive as de regiao, que o plano cria no passo 5) seria vista como cliente, e mod que pergunta o lado em
`getBlock` ou `getTileEntity` se comportaria errado. Agora tambem devolve `SERVER` quando
`Paralelo.ehThreadDeRegiao(thread)`:

```java
if ((thr.getName().equals("Server thread")) || hoshiestar.paralelo.Paralelo.ehThreadDeRegiao(thr)) // Hoshiestar
```

- **Criterio**: o nome da thread comeca com `Hoshiestar Regiao #` (nome fixado na secao 2 do plano: "Hoshiestar Regiao #i").
  O plano deixa a classe `ThreadRegiao` para o passo 5; ate la nao existe criterio melhor que o nome, que e o mesmo tipo de
  criterio que o FML ja usa para "Server thread". Quando `ThreadRegiao` existir ela tem de usar esse prefixo
  (`Paralelo.PREFIXO_THREAD_REGIAO`), ou o criterio muda aqui.
- **Interruptor**: `Paralelo.LIGADO` (`public static final boolean`, lido do config uma vez) e o primeiro teste de
  `ehThreadDeRegiao`; o segundo (passo 3) e `Paralelo.aceito()`. Desligado ou recusado, o resultado e sempre o original,
  mesmo que um plugin crie uma thread com esse nome.
- **Custo**: o teste novo so roda quando o nome nao e `Server thread` (curto-circuito do `||`); desligado, e uma leitura de
  campo estatico final.
- **Limite**: o criterio por nome pode ser enganado por quem criar uma thread com esse nome com o paralelo ligado. Aceito:
  quem pode criar thread arbitraria no processo ja pode tudo, e o mesmo vale para o nome `Server thread` hoje.

## 5. Testes

`src/test/paralelo/teste-paralelo.bash <workspace>` (roda dentro do `servidor/test.sh`), no JDK 21 (o JDK 8 só compila):

- `TesteRecusas`: cada recusa sozinha, faixas (limites validos e invalidos de cada chave), classes, ordem fixa dos motivos,
  desligado;
- `TesteParaleloConfig` (duas vezes, com `paralelo.ligado` true e false): arquivo ausente, valores validos, lixo, chave
  desconhecida, secao errada, arquivo ilegivel, secao ausente de arquivo antigo; registro; `Paralelo.LIGADO`; criterio de nome;
  texto do comando;
- `TesteParaleloBytecode`: `Paralelo.LIGADO` e `public static final boolean`, atribuido uma vez em `<clinit>`; as classes do
  paralelo nao citam Minecraft/Bukkit/Forge; com o build rapido feito, `getEffectiveSide` tem uma chamada ao paralelo depois do
  teste original e nenhuma outra classe de `net/minecraft` ou `cpw` cita `hoshiestar/paralelo` fora o `MinecraftServer`
  (gancho do `congelar`, passo 2).

- `TesteCongelar` (passo 2; com e sem `-Dhoshiestar.paralelo.teste=true`): a ferramenta `congelar` (secao 7); e o
  `TesteParaleloBytecode` agora aceita o `MinecraftServer` citando o paralelo, so o `Congelar`, com as duas chamadas do
  tick atras de `Congelar.TESTE` seguido de `IFEQ`;
- `TesteNucleoCasos` e `TesteNucleoCarga`: o nucleo de concorrencia (secao 6.5).
- `TesteFaseParalela` e `TesteParaleloJogo` (passo 6): o modo paralelo (secao 10.9).

**Nao verificado**: `getEffectiveSide` em execucao dentro do jogo (precisa de servidor; aqui so o bytecode e o criterio de
nome foram conferidos); o custo do teste novo no JIT; "desligado igual ao jar anterior" em tres medianas (criterio de
pronto do passo 1, medicao do coordenador, D-62).

## 6. Nucleo de concorrencia (passo 5 do plano; ligado ao jogo pela `FaseParalela`, secao 10)

Pacote `hoshiestar.paralelo`, sem nenhuma classe do Minecraft, do Bukkit ou do Forge (conferido pelo
`TesteParaleloBytecode`). Quem usa entrega as regioes por uma interface e recebe o resultado; o jogo entra pela `FaseParalela` (secao 10).

Termos: *lote* = os tiles de uma regiao neste tick, na ordem original; *item* = um tile do lote; *trabalhador* = thread de
regiao; *barreira* = a thread do servidor espera todos os lotes fecharem; *ponto seguro* = o intervalo entre dois itens,
onde um trabalhador pode parar sem deixar nada pela metade; *pedido delegado* = a operacao proibida que o trabalhador
entrega para a thread do servidor rodar; *portao* = onde uma thread que nao e do servidor nem de regiao espera a barreira;
*monitor* = a trava de um bloco `synchronized`.

### 6.1 Classes

| Classe | Papel |
|---|---|
| `Trabalho` (interface) | O lote como o nucleo o ve: `chave`, `tamanho`, `custo`, `ticar(i)`, `descrever(i)`. O `Lote` do passo 4 implementa. |
| `Operacao` (interface) | A operacao de um pedido delegado (o metodo original). |
| `Ambiente` (interface) | Log, log de erro e o relogio do tempo dos lotes. |
| `Barreira` | O coordenador: `abrir`, `rodar`, `fechar` (thread do servidor); `papel`, `pedir`, `portao` (guardas); `abortar`, `encerrar`. |
| `Fase` | Uma fase: os lotes de um tick (lista imutavel), o contador de pega e o de lotes fechados. Estados em `Fase.Estado`. |
| `Andamento` | O andamento de um lote na fase: itens feitos, se ficou sujo, e o `Fecho` (como terminou). |
| `Trabalhador`, `ThreadRegiao` | O laco de cada thread de regiao (`daemon`, nome "Hoshiestar Regiao #i"). |
| `Pedido`, `Preso` | O registro de um pedido delegado (com a pilha de quem pediu) e de quem nao parou no prazo. |
| `Despejo` | Texto das pilhas (`Thread.getStackTrace`, `findDeadlockedThreads`). So le; nao interrompe ninguem. |

### 6.2 Estados e uso

`FECHADA -> MONTANDO` (`abrir`) `-> RODANDO -> JUNCAO` (`rodar`) `-> FECHADA` (`fechar`). So a thread do servidor muda o
estado. `rodar(lotes)` publica os lotes (mais caros primeiro), espera todos fecharem, atende os pedidos delegados enquanto
espera e so entao volta, ja em JUNCAO, com o `Andamento` de cada lote. Lista vazia nao acorda ninguem. Uma fase esquecida
em MONTANDO e descartada no `abrir` seguinte ou no `encerrar`, sem esperar ninguem.

Como um lote pode terminar (`Andamento.Fim`): `COMPLETO`; `ERRO` (um item lancou; o resto nao rodou); `SUJO` (um pedido
escreveu nesta regiao; parou no fim do item corrente e o resto fica para a juncao); `SOBROU` (nenhum item rodou, porque a
fase parou de entregar lotes: fica para a juncao); `ABORTADO` (parada do servidor; parou entre dois itens); `MORREU` (a
thread acabou com o lote aberto; o item da vez pode ter ficado pela metade).

`abrir` devolve `false`, com motivo, e nenhuma fase abre mais, depois de: `abortar`, `encerrar`, ou a morte de uma thread
de regiao. O erro de um item nao quebra a barreira (o que fazer com ele, `ao_falhar`, e do passo 6).

### 6.3 Regras (cada uma tem teste; a tabela completa esta no relatorio do passo 5)

1. Cada lote e ticado por uma thread so, em ordem, e fechado uma vez. A barreira so passa com todos fechados.
2. A operacao de um pedido delegado roda na thread do servidor, com nenhum outro trabalhador dentro de um item: os outros
   param no fim do item corrente ou no comeco do proprio pedido. **Prazo nenhum libera a operacao**; a cada fatia
   (`aviso_espera_s`) sai um aviso com as pilhas.
3. Dois pedidos: um por vez, o do lote de menor chave primeiro. Quem ja foi respondido continua parado ate a fila esvaziar.
4. Pedido feito pela thread do servidor enquanto atende outro (guardas aninhadas) roda direto e nao conta de novo.
5. Depois do primeiro pedido, erro, aborto ou morte, nenhum lote novo comeca.
6. Thread estranha no `portao` com a fase rodando espera a barreira; interrupcao nao a faz passar (a espera continua e o
   sinal e reposto na saida). Quem esperava e liberado quando a barreira passa, e a fase seguinte so e publicada depois de
   cada liberado ter acordado e saido do `portao` (a "confirmacao do portao"; sem ela, com fases seguidas, ele poderia
   nunca passar). **A confirmacao nao garante que a escrita dele termina antes da fase seguinte**: ela so diz que a thread
   acordou; a escrita vem depois de `portao` voltar e pode cair com a fase seguinte ja rodando (e o limite "o portao so
   segura a entrada", secao 6.4). A confirmacao tambem poe a thread do servidor para esperar o escalonamento de uma thread
   de plugin, com aviso a cada fatia.
7. Excecao unica do portao: a thread estranha segura o monitor indicado e a thread do servidor esta atendendo um pedido
   que declarou esse monitor. Os trabalhadores estao todos parados, a thread estranha passa. A que ja esperava no portao
   passa antes de a operacao comecar (a thread do servidor passa pelo monitor antes); a que chega durante a operacao
   escreve junto com a thread do servidor (a corrida que ja existe em serie entre uma thread de plugin e o tick); e nenhum
   trabalhador volta a rodar enquanto uma delas ainda segura o monitor (a thread do servidor passa pelo monitor de novo
   depois da operacao). **A thread do servidor nao segura o monitor enquanto a operacao roda** (revisao do passo 6, I2):
   uma operacao que nao volta deixa o monitor livre para a parada do servidor.
8. `abortar(prazo)`: ninguem pega outro item, os pedidos pendentes ainda sao atendidos, a chamada espera os trabalhadores
   sairem do item em que estao (volta assim que o ultimo sai, ou no prazo, dizendo quem ficou no meio de um item), e **so
   depois dessa espera** o portao abre. `encerrar(prazo)`: o mesmo, e as threads acabam. Nenhuma das duas esperas e
   largada por interrupcao de quem chama: a espera continua ate o prazo e o sinal e reposto na saida.
9. Nenhuma thread e interrompida pelo nucleo, e ele nunca chama codigo de fora com a trava dele na mao.

### 6.4 Limites conhecidos

- **O portao so segura a entrada.** Uma escrita de thread estranha que passou pela guarda fora da fase (ou que o portao
  acabou de soltar) e ainda esta em curso quando a fase seguinte abre corre contra os trabalhadores (em serie ela corre
  contra a thread do servidor). O plano aceitou assim (secao 3: "espera a barreira e segue"). **Nao e "como hoje" para a
  conferencia das fotos** (revisao final do passo 9, I1): se essa escrita mexe numa lista que a foto dos invariantes le e
  cai entre a foto "antes" e a "depois", a fase ve a diferenca sem pedido delegado. Antes da correcao isso era "invariante
  da fase quebrado" e parava o servidor (`ao_violar: parar`). Desde o fork `8773874f` a escrita de fora anota a hora e a
  fase que comeca menos de 1 s depois nao compara as fotos (secao 10.12); sobra a escrita que leva mais de 1 s entre a
  guarda e a lista (m-B), que ainda da a violacao falsa. No modo `sombra_ordenada` a foto da fase nao tem essa dispensa
  (m-F da revisao da correcao): a mesma escrita entre as duas fotos segue `ao_violar`.
- **A excecao do monitor depende de quem declara.** O pedido tem de dizer de qual monitor a operacao pode precisar.
  Operacao que toma um monitor nao declarado (mesmo no meio dela), ou outra trava qualquer que uma thread parada no
  portao segura, trava: a thread do servidor fica na operacao e a barreira nao passa (so `abortar` destrava). O aviso de
  quem pediu, a cada fatia, mostra a pilha da thread do servidor. **Regra para o passo 6: toda guarda declara o monitor do
  gerenciador de plugins (`SimplePluginManager`) em todo `pedir` e em todo `portao`, e nao so a guarda do `callEvent`**
  (um `setBlock` delegado pode disparar um evento sincrono do Bukkit no meio dele).
- **Como a operacao roda com o monitor declarado (mudou na revisao do passo 6, I2).** Antes o nucleo rodava a operacao
  dentro de `synchronized (monitor)`; uma operacao presa deixava a thread do servidor dona do monitor do gerenciador de
  plugins e o `stopServer` vindo de outra thread travava em `disablePlugins()`, sem salvar nada. Agora
  (`Barreira.executar`): (1) a thread do servidor **passa** pelo monitor (entra e sai), esperando a thread estranha que
  foi liberada no portao; (2) roda a operacao **fora** dele, com a excecao ligada (quem tomar o monitor e chegar ao portao
  passa, em vez de esperar com ele na mao); (3) passa pelo monitor de novo e desliga a excecao la dentro, antes de os
  trabalhadores voltarem. O que se perdeu: uma thread de plugin que toma o monitor **durante** a operacao escreve junto
  com a thread do servidor (antes ela so entrava no monitor depois da operacao). E a mesma corrida que existe em serie.
- **O trabalhador nao pode segurar monitor ao pedir** (as guardas ficam na entrada dos metodos). Se segurar um que a
  operacao precisa, trava do mesmo jeito.
- Thread de regiao morta nao e recriada: a fase em curso termina como falha e nenhuma outra abre.
- **`Thread.stop` numa thread de regiao nao e suportado**: trava o servidor. A morte assincrona pode deixar a trava do
  nucleo sem dono valido na fila, e a thread do servidor nunca mais sai da barreira, sem despejo (medido na revisao do
  passo 5, so no Java 8; no Java 21 `Thread.stop` nao existe mais). Nada no fork chama `Thread.stop`.

### 6.5 Testes

`teste-paralelo.bash` roda os tres no JDK 21. Com `--rapido` (o que o `servidor/test.sh` normal passa) a dose e curta;
sem a opcao, os testes recebem `-Dhoshiestar.teste.completo=true`.

- `TesteNucleoCasos`: casos montados, um por requisito da linha 5 do plano: estados da fase; ordem de pega; erro injetado;
  lote que dorme (rapido: 440 ms com fatia de 100 ms; completo: 20 s com fatia de 5 s), um despejo por fatia e ninguem
  interrompido; thread que morre (a unica, e uma de tres); pedido delegado (roda na thread do servidor e sozinho, excecao
  devolvida, dois juntos, aninhado, operacao que so termina na thread do servidor, espera longa, suja outro lote,
  trabalhador sem monitor pelo `ThreadMXBean`); portao (sem monitor, com monitor, com monitor e pedido nas duas formas,
  outro monitor, thread estranha que toma o monitor logo depois de a thread do servidor sair dele, confirmacao antes da
  fase seguinte com 64 threads, fases coladas, quatro threads estranhas que chegam com interrupcao pendente e ficam
  debaixo de uma tempestade de interrupcoes); abortar (todos param, um preso, com pedido pendente, no meio de uma
  operacao com outro trabalhador parado na pausa, com um trabalhador no meio de um pedido e os outros ociosos, chamado
  por thread com interrupcao pendente e debaixo de tempestade, com threads estranhas no portao que so podem passar depois
  do fim do item em curso, com o trabalhador no ultimo item do lote e com a thread morrendo logo depois dele (a chamada
  volta em dezenas de milissegundos, nao no prazo), pela thread do servidor, em MONTANDO); encerrar (e com um
  preso; e chamado por uma thread com interrupcao pendente: thread ociosa 200 vezes, tres threads no meio de um item
  com uma que demora a acabar, e um preso; e com threads estranhas no portao e um item em curso); thread do servidor
  interrompida na barreira.
- `TesteNucleoCarga`: regioes falsas de custo sorteado. (1) ticks seguidos com 1 a 8 threads (rapido: 15 mil por numero de
  threads; completo: 1 milhao): cada lote exatamente uma vez, itens em ordem, uma thread por lote, fase so termina com
  todos. (2) caos com 1, 2, 3, 4, 6 e 8 threads (rapido: 4 mil ticks; completo: 150 mil): pedidos com e sem monitor,
  aninhados, com excecao e sujando outro lote, erros de item e duas threads estranhas no portao, tudo junto; confere que
  nenhuma operacao rodou junto com outro trabalhador e, com o resto rodado em serie numa juncao falsa, que cada item rodou
  exatamente uma vez.
- `TesteNucleoSonda`: instante sorteado com oraculo proprio, que nao le estado interno do nucleo (veio da revisao do
  passo 5). Cada repeticao (rapido: 4 mil; completo: 40 mil) cria uma barreira, roda ate 25 fases e deixa cair, num instante
  sorteado, `abortar`, `encerrar`, a morte de uma thread, interrupcoes na thread do servidor ou um item preso com
  `abortar` de prazo curto, no meio de pedidos, de operacoes de 0,1 a 1 ms e de ate tres threads estranhas no portao; no
  fim, `encerrar`, uma vez em quatro chamado por uma thread ja interrompida. Uma vez em tres quem chama `abortar` ou
  `encerrar` no meio da fase chega com interrupcao pendente, e uma vez em quatro a thread estranha chega assim ao portao.
  Confere: nenhum item junto com uma operacao ou com uma escrita pela excecao do monitor, nenhum item depois de `abortar`
  voltar vazio, cada item no maximo uma vez, nenhum despejo; quem sai do portao por ter esperado nao ve item em curso na
  fase em que chegou; quem sai pelo portao aberto, sem prazo vencido, nao ve item em curso; `abortar`/`encerrar` sem item
  preso volta em menos de 3 s e com o sinal reposto. Os casos montados pegam o defeito na intercalacao que alguem pensou;
  a sonda sorteia a intercalacao.

O caso "thread estranha que toma o monitor logo depois" precisa de uma ordem que nao se monta por fora: a thread estranha
tem de chegar a trava do nucleo antes da thread do servidor, que acabou de sair do monitor. O teste pega a trava interna
da `Barreira` por reflexao (campo `trava`); se o campo mudar de nome, o caso falha com `NoSuchFieldException`.

Os casos nao dependem de a maquina estar folgada (80 execucoes seguidas com quatro JVMs ao mesmo tempo, nos dois JDKs,
todas verdes). A prova dos proprios testes e por mutacao: `src/test/paralelo/mutacoes-nucleo.py <workspace>` poe 37
defeitos no nucleo, um de cada vez numa copia das fontes, e roda os testes rapidos no JDK 21 (compila com o javac 8); cada defeito tem de ser
pego (na rodada de 2026-11-27, com a suite completa rodando ao mesmo tempo na maquina, os 37 foram pegos; uma rodada
anterior, com 32, deixou escapar uma vez `acorda_na_fase_vazia`, cujo teste lia o contador cedo demais e foi corrigido).
Com `--sonda` roda so a `TesteNucleoSonda` contra cada defeito (o dente da sonda sozinha). Leva uns 25 a 45 minutos e nao roda dentro do `servidor/test.sh`: rode quando mexer no nucleo ou nos testes.

**Nao verificado** (passo 5; o que o passo 6 fechou esta na secao 10.10): o custo por item do ponto seguro e da contagem
(duas leituras e uma escrita `volatile` por item) nao foi medido sozinho; o comportamento com as classes do jogo sendo
carregadas pela primeira vez numa thread de regiao.

## 7. Ferramentas de teste (passo 2 do plano)

Tudo daqui so existe com a propriedade da JVM `-Dhoshiestar.paralelo.teste=true` ou fica fora do jar (scripts em
`src/test/paralelo/ferramentas/`). Independe de `paralelo.ligado`: as execucoes de referencia do plano sao com o recurso
desligado.

### 7.1 `hoshie paralelo congelar <tick>`

Quando o tempo total do mundo 0 (`getTotalWorldTime`, o `Time` do `level.dat`) chega ao tick pedido, o servidor **para
de ticar todos os mundos** e **salva uma vez** (jogadores e mundos, como o `save-all`). Depois, o `stop` salva de novo o
mesmo estado. Serve para comparar dois mundos salvos no mesmo tick exato com `tools/mundo_comparar.py mca`, no lugar da
foto de `hoshie regioes foto`, que quebra com o EndlessIDs (D-58).

- Sem numero: mostra o estado (tick atual do mundo 0, pedido, congelado ou nao).
- O tick tem de ser pelo menos o atual + 2 (o comando roda no fim do tick; um tick que ja passou ou que acabaria de
  passar daria um mundo congelado fora do pedido). Um pedido novo troca o anterior; depois de congelar nao ha outro pedido
  nem descongelar: a saida e o `stop`.
- Se o mundo 0 pular o tick (nao acontece no laco normal), congela no primeiro tick acima e o log diz o pedido e o real.
- Log: `paralelo (teste): mundos congelados no tick T do mundo 0 (pedido T); salvamento pedido. Pare com 'stop'.`

Codigo: `hoshiestar.paralelo.Congelar` (sem Minecraft) e um patch em `MinecraftServer.updateTimeLightAndEntities`
(marcado `// Hoshiestar`): antes do laco dos mundos, `if (Congelar.TESTE && Congelar.antesDosMundos(tempoDoMundo0))
hoshieSalvarCongelado();` e, como primeira linha do laco, `if (Congelar.TESTE && Congelar.congelado()) continue;`.
`Congelar.TESTE` e `public static final boolean`, lido uma vez da propriedade: sem ela, o gancho e um teste de campo falso
(comportamento original). Uma thread so: o gancho e o comando rodam na thread do servidor.

**O que continua rodando depois de congelar** (limite da ferramenta): rede, comandos, agendador do Bukkit (tarefas de
plugin), fila de tarefas do servidor, eventos de tick do servidor do FML (mods que mexem no mundo por evento de tick do
servidor, e nao do mundo, continuariam mexendo), descarga de dimensao vazia (salva o mesmo estado) e o autosave. So os
mundos param: tick do mundo, entidades, tiles e rastreador de entidades.

### 7.2 Montagens e roteiro (`src/test/paralelo/ferramentas/`)

- `b_monta_paralelo.py <copia> [--bases 16] [--espaco 64] [--hostil sim|nao]`: numa copia de teste ligada (mundo plano),
  monta perto do spawn uma grade de mini-bases (16 a 32; espaco padrao 64 blocos = 4 secoes, duas bases nunca se juntam).
  Cada mini-base, num piso de pedra: bau simples, bau duplo e bau-armadilha com itens fixos (quantidade depende do numero
  da base), bau de ender e mesa de encantamento. Sem comparador, sem funil, sem mob. **Montagem hostil** no centro da
  grade: composter do EtFuturum em cima e na frente de um funil vazio, barril do EtFuturum encostado num bau e outro em
  cima. Salva antes de ler o spawn do `level.dat`; confere cada bloco com `testforblock`. Os aneis de funis da onda 2 nao
  existem (o funil saiu da primeira entrega, decisao 39a). `--so-comandos arq` grava os comandos sem servidor.
- `b_roteiro_paralelo.py`: `base` (liga, regras fixas: sem mob, sem fogo, sem ciclo do dia, tempo limpo, pacifico; monta;
  `save-all`; para; guarda o mundo), `congelado` (restaura o mundo base, liga com a propriedade de teste, pede `congelar` no
  `Time` da base + `--ticks`, espera o log, para, guarda o mundo), `medir` (restaura, liga, 15 leituras de `forge tps` a
  cada 20 s, mediana do "Mean tick time"), `parar`. Um servidor por vez; para sempre com `stop`; nunca usa `kill` (se o
  `stop` for ignorado por 5 min, guarda dois thread dumps e avisa). Propriedades extras com `--prop=-Dx=y`.
- `b_comparar_montagem.py <mundo-X> <mundo-Y>`: compara so as posicoes da montagem (bloco e NBT inteiro do tile) e, a
  parte, tudo dentro dos chunks da montagem. Reusa `tools/mundo_comparar.py` e `tools/mundo_nbt.py` do repositorio.

### 7.3 Resultado no modpack (2026-11-27, carga sintetica: indicacao)

Duas execucoes desligadas, do mesmo mundo base, congeladas no tick 13883 (1200 ticks depois do boot): **zero diferencas
nas 707 posicoes da montagem** (65 baus, 16 mesas, 16 baus de ender, funil, composters, barris e pisos). O mundo inteiro
(`mundo_comparar.py mca`, 1377 chunks) deu **7 diferencas, nenhuma da montagem**: 3 cristais do ChromatiCraft
(`CCTileCrystalEncrusted`) que cresceram numa execucao e nao na outra (sorteio do mod; um deles encostado numa mini-base)
e um item no chao num chunk fora da area do spawn que ficou carregado por tempos diferentes (`ticksLived` 451 x 118). O
mundo plano do modpack tem estruturas de mod geradas (cristais, pilones, nos) e 32 entidades: a comparacao do mundo
inteiro so da zero sem elas. Uma terceira execucao (mesmo tick) usada como `--baseline`: as 7 diferencas aparecem tambem entre a
primeira e a terceira (que diferem em 11 pontos do mesmo tipo), e a montagem deu zero de novo. Detalhe no relatorio do passo 2 (fora do repositorio).

**Nao verificado**: `congelar` com jogador conectado (o jogador continua mandando pacotes de movimento com o mundo
parado); mod que mexe no mundo por evento de tick do servidor depois de congelar; `congelar` em outro mundo que nao o 0
como relogio (o relogio e sempre o mundo 0).


## 8. Modo sombra (passo 3 do plano)

Com `paralelo.ligado: true`, `modo: sombra` e o recurso aceito no boot, o laco de tiles do mundo da `dimensao` escolhida
ganha um "ensaio" da fase paralela que **nao muda nada no jogo**: todo tile continua ticando em serie, pela chamada
original, na ordem de sempre. O servidor so classifica as regioes, abre um contexto "lote R" em volta de cada tile que
estaria na fase, e as guardas contam o que, na fase de verdade, seria ilegal. Recusado ou desligado: nenhum gancho faz
nada alem de um teste de campo `static final`.

### 8.1 Linhas no `World.updateEntities` (marcadas `// Hoshiestar - paralelo`)

| Linha | Onde | O que faz |
|---|---|---|
| `GanchosParalelo.abrir(this)` | antes do laco de tiles (W:2533), sem variavel local nova | portoes da dimensao e classificacao (so leitura); fase em MONTANDO |
| `if (... despachar(this, tileentity)) continue;` | uma linha antes do gancho do orcamento, depois do trecho que o DragonAPI reescreve | em sombra **sempre devolve falso**; se o tile e de regiao elegivel, abre o contexto e tira a foto dos invariantes |
| `GanchosParalelo.fimTile(this)` | depois do update (junto do `fimTE` do medidor) e no `catch` | confere os invariantes e fecha o contexto |
| `GanchosParalelo.fimLaco(this)` | depois do laco (junto de `Marcas.tile(null)`) | fase FECHADA; publica os numeros |

As regras de bytecode da secao 2 do plano valem e sao testadas na classe final (secao 8.5): o tile continua no slot 9, o
metodo continua com uma so chamada de tick, nenhuma chamada `isInvalid`/`blockExists` nova antes do trecho do DragonAPI.
Fase esquecida em MONTANDO (excecao de tile em serie) e descartada no proximo `abrir`.

### 8.2 Classificacao e guardas

**Classificacao** (`Classificador`, funcao pura sobre uma `Visao`): regiao do mapa do orcamento elegivel quando todos os
tiles validos dela sao de classe liberada (mesa, bau/bau-armadilha, bau de ender; G3), nenhum aparece duas vezes (G4), os
3x3 chunks em volta de cada um estao carregados e sao da regiao (G1), bau e bau de ender estao fechados, cada vizinho bau
tem tile valido (o tick nao cria tile), e a regiao nao esta em corte nem suspensa (G2). Tile invalido esquecido nao conta.
Tile sem regiao fica em serie. A leitura nunca carrega chunk (confere `chunkExists` antes de ler bloco vizinho) e nunca
chama `TileEntity.hasWorldObj` (o AM2 troca esse metodo e escreve num mapa). **Portoes da dimensao** (G5): aquecimento
(`aquecimento_ticks`), e os sinais, que fecham por `sinal_ticks`: medidor ou observador ligados, mapa ausente, captura de
blocos/drops ligada, limitador do Spigot abaixo de 1000 ms, profiler de geracao do DragonAPI ligado, observador ou
watcher novo no DragonAPI depois do boot. O firewall nao e perguntado em sombra (a chamada original ja pergunta); a
pergunta no despacho e do passo 4.

**Guardas** (`Guardas.decidir`, funcao pura; `GanchosParalelo` e `GanchosEventos` traduzem a posicao em regiao):

| Categoria | Pontos | Com contexto aberto (tile de regiao elegivel) |
|---|---|---|
| leitura | `getBlock`, `getTileEntity` | fora do dono (outra regiao, sem regiao, outro mundo) = violacao |
| proibida | `setBlock`, `setBlockMetadataWithNotify`, `notifyBlockOfNeighborChange`, `setTileEntity`, `removeTileEntity`, `addTileEntity`, `func_147448_a`, `addEntity`, `removeEntity`, sorteio no `world.rand` do mundo, `loadChunk`, chunk faltando em `provideChunk`, `EventBus.post`, `sendPacket`, `saveAllChunks`, `saveAllWorlds` | violacao |
| dono | `func_147453_f`, `markTileEntityChunkModified` | fora do dono = violacao |
| adiada | `scheduleBlockUpdateWithPriority`, `func_147446_b`, `addBlockEvent`, os 11 metodos `void` que percorrem `worldAccesses` | adiado (o bau de ender gera um evento de bloco a cada 20 ticks) |
| evento Bukkit | `callEvent` | violacao so com ouvinte |

Sem contexto: escrita de bloco, tile ou entidade por tile em serie numa regiao elegivel = **lote sujo**; thread estranha
escrevendo, carregando chunk ou salvando com a fase em MONTANDO = **portao**. "Seria ilegal" = violacoes + portao. A
primeira ocorrencia de cada combinacao (operacao, resultado) vai ao log com a pilha; as outras so somam.

**Invariantes** (`Invariantes`): foto antes e depois de cada tile no contexto: objeto e tamanho das listas de tiles, de
tiles pendentes e de entidades; versao do mapa de chunks; tamanho da fila de ticks agendados; objeto do mapa de regioes;
captura de blocos desligada. Diferenca sem violacao de guarda no mesmo tile = "invariante quebrado".

### 8.3 Por que nao muda o jogo

`despachar` so devolve falso (conferido no bytecode: todo `ireturn` vem de `iconst_0`), entao nenhum tile e pulado nem
desviado. Os adaptadores (`GanchosParalelo`, `GanchosEventos`, `ColetaFatosJogo`) nao escrevem em campo de classe que nao
seja do hoshiestar e so chamam metodos de leitura do jogo (lista fechada no `TesteParaleloBytecode`). As leituras da
classificacao tem os mesmos efeitos laterais das leituras do proprio tick (cache de 4 chunks, `lastAccessedTick`), que nao
vao para o mundo salvo. A prova no modpack e o diferencial desligado x sombra (secao 8.6).

### 8.4 Fatos do jogo coletados no boot (decisao 39d)

`ColetaFatosJogo`, no servidor pronto: dimensoes registradas (`DimensionManager.getIDs`), classe do `rand` do mundo da
dimensao, hodgepodge (`FixesConfig.addSimulationDistance_WIP` e `preventChunkLoadingFromBlockUpdates`, por reflexao),
DragonAPI (observadores do `ChunkRequestEvent` e watchers do `TileUpdateEvent`, campos estaticos lidos por reflexao),
firewall (`WorldMutationGuard.allowTileEntityTick(TileEntity, World)` publico estatico booleano), mixins mesclados nas
classes do caminho (anotacao `MixinMerged`, visivel em execucao), cadeia de transformadores do class loader e SHA-256 dos
jars travados (achados pelo recurso de uma classe que so eles tem, sem carregar a classe). O que nao der para ler fica
`null` e a interpretacao (`ColetaFatos`, funcao pura) transforma em recusa: **nunca fail-open**. Mod ausente nao e fato
faltando, mas "ausente" so vale se o codigo do jar tambem sumiu: cada trava tem os prefixos de pacote do jar, e recurso-sonda
ausente com algum mixin ou transformador desses pacotes presente (mod atualizado, classe-sonda mudou de lugar) tira as
classes da trava; para hodgepodge, DragonAPI e firewall a presenca vira "nao lida" (recusa). Lista de mixins vazia com
algum jar travado presente tambem e "nao lida" (anotacao `MixinMerged` nao visivel). Vetor de ouvintes do DragonAPI de
tipo inesperado e "nao lido", nao "vazio" (revisao do passo 3, I1). O log diz so nomes de classe e ligado/desligado. Listas com veredito embutidas em `Travas` (passo 0, secao 7, e
o dump do passo 2). Propriedade de teste (so com `-Dhoshiestar.paralelo.teste=true`):
`-Dhoshiestar.paralelo.teste.esconder=dimensoes,rand,hodgepodge,dragonapi,firewall,veredito` trata esses fatos como nao
lidos.

**Limite:** o boot so ve mixins (pela anotacao) e a lista de transformadores. Um transformador ASM ja revisado que passe a
injetar noutro metodo, ou um jar novo com o mesmo nome de transformador, so e pego pelo SHA-256 (jars travados) ou pelo
teste de bytecode na classe final (8.5), que precisa de um boot com dump.

### 8.5 Teste de bytecode na classe final

`TesteBytecodeFinal <pasta loader/ do dump> src/test/paralelo/bytecode-permitido.txt` (roda no `teste-paralelo.bash`
quando `HOSHIE_PARALELO_DUMP` aponta a pasta): regras (a), (b) e (c) em `World.updateEntities`, os ganchos do paralelo no
lugar e atras de `Paralelo.LIGADO`, e a lista permitida por metodo do caminho de cada classe liberada (tirada do dump do
passo 2, revisada; cada alvo de terceiros tem o veredito anotado no arquivo). Alvo novo = a classe sai ate nova revisao.
O dump sai de um boot com `-Dlegacy.debugClassLoadingSave=true` (o RetroFuturaBootstrap grava em `RFB_CLASS_DUMP/`).

### 8.6 Resultado no modpack (2026-11-27, carga sintetica: indicacao)

Copia nova de `prepare-test-env.sh`, 127.0.0.1, modo offline; todos os boots parados com `stop`, nenhum `kill`.

- **Coleta dos fatos e recusas em boot real.** Com tudo certo: "aceito no boot (modo sombra, classes efetivas [mesa, bau,
  bau_ender])", as 11 travas com SHA-256 conferindo, 52 mixins e 129 transformadores com veredito. Com
  `-Dhoshiestar.paralelo.teste.esconder=` os seis fatos: sete recusas (uma por fato, mais a da lista de dimensoes), recurso
  RECUSADO, nenhum gancho roda. No mesmo boot, `preventChunkLoadingFromBlockUpdates` ligado no `hodgepodge.cfg` da copia foi
  lido como "ligado" e os dois mixins `PreventChunkLoading` apareceram como "sem veredito".
- **Classes finais** (boot com dump): `TesteBytecodeFinal` 37/37; as tres classes liberadas pelo bytecode final.
- **Log do boot:** Opis "Found World.updateEntities()", firewall "Patched TileEntity tick gate at World#updateEntities",
  DragonAPI "Successfully applied TILEUPDATE".
- **Desligado x sombra, congelados no mesmo tick.** Montagem do passo 2 (spawn): 0 diferencas em 707 posicoes; mundo
  inteiro: so cristais do ChromatiCraft que crescem por sorteio (mesmo tipo de variacao de D1 x D3 do passo 2). A regiao do
  spawn nunca e elegivel (tem um `TileEntityMobSpawner` gerado pelo mundo). Por isso houve uma segunda rodada com tres
  ilhas longe do spawn, cada uma mantida carregada por um bot parado: so a ilha A ficou elegivel (as outras tem spawner
  gerado); D2 x S2 deu **0 diferencas na ilha A** (mini-base inteira); as 56 diferencas do mundo inteiro estao no spawn e
  nas ilhas B e C (crescimento, idade de itens e entidades que dependem do horario de entrada dos bots).
- **2 h em sombra** (143.120 ticks, 1,70 milhao de tiles abertos no contexto, um bau simples e um duplo quebrados e
  repostos na ilha elegivel, profiler do Opis ligado 90 s): "seria ilegal" = 0, invariantes quebrados = 0, lotes sujos = 0,
  erros nossos = 0; adiados = 7.088 (eventos de bloco do bau de ender, o esperado), leituras no dono 19. O Opis rodou sem
  excecao.
- **Custo** (JFR 15 min, servidor quase ocioso): 2,9% das amostras da thread do servidor tem codigo do paralelo em algum
  quadro, 1,1% no topo (metade em `VisaoMinecraft.te`, a leitura da lista de tiles); classificacao media 0,15 ms por tick,
  pior 23 ms (um tick, no comeco). Indicacao, nao medicao de producao.

**Nao verificado:** a ilha A teve 12 tiles no contexto por tick para 6 tiles gravados no mundo (o G4 so pega o mesmo objeto
duas vezes; se a lista de tiles tem objetos diferentes na mesma posicao, nao foi conferido); sombra com mais de uma regiao
elegivel; leitura de tile fora do dono, escrita de tile em serie em regiao elegivel e thread estranha com a fase aberta no
jogo de verdade (so nos testes isolados; no modpack os contadores ficaram em zero).


## 9. Modo sombra_ordenada (passo 4 do plano)

Com `paralelo.ligado: true`, `modo: sombra_ordenada`, `parada.ligado: true` (decisao 38c; sem a parada o boot recusa) e
o recurso aceito, a classificacao e a mesma do modo sombra. A diferenca: o tile de regiao elegivel **nao tica no laco**.
Ele vai para o **lote** da regiao, na ordem do laco, e o laco segue. Depois do laco, a **thread do servidor roda os lotes
sozinha**, um por vez, com os **adiamentos**, e faz a **juncao**. Nenhuma thread de regiao e criada: e a prova da ordem e
da juncao sem concorrencia (secao 2 do plano). O nucleo do passo 5 nao e usado; o lote ja implementa o `Trabalho` dele e a
juncao recebe os mesmos `Andamento` que a `Barreira` devolve, para o passo 6 so trocar quem roda os lotes.

### 9.1 Classes

| Classe | Papel | Minecraft? |
|---|---|---|
| `Lote` | tiles da regiao na ordem do laco, adiados na ordem da anotacao, tempo, e dois cursores: `proximo` (proximo tile) e `aplicados` (adiados). Os dois sobem ANTES do passo: o que lancou nunca roda de novo | nao |
| `Adiado` | uma operacao anotada; `aplicar()` chama o metodo original com os argumentos guardados | nao |
| `Ordenada` | roda os lotes na thread do servidor, por chave, e fecha um `Andamento` por lote | nao |
| `Juncao` | por lote, na ordem da chave: aplica os adiados, depois roda em serie o resto que nao rodou; `emergencia`; politica da secao 9 do plano (`decidir`) | nao |
| `Injecao` | pedido de `injetar quebrar` (so com a propriedade de teste) | nao |
| `OrdenadaJogo` | despacho (com a pergunta ao firewall), a fase no fim do laco, o tick de cada tile com a reconferencia, crash da politica `parar`, `injetar quebrar` | sim |
| `GanchosAdiados` | os 15 pontos "A" (abaixo): contam como antes e, com um lote aberto, anotam no lote em vez de rodar | sim |

### 9.2 O tick, passo a passo

1. `abrir` (antes do laco): classificacao (igual ao sombra); lotes vazios.
2. Laco original. Na linha do despacho, o tile de regiao elegivel e classe liberada: pergunta ao firewall
   (`WorldMutationGuard.allowTileEntityTick(te, world)`, por reflexao, a mesma pergunta que a chamada do firewall no laco
   faria); "nao" = o tile nao tica (como no original); "sim" = vai para o lote; `continue`. Os outros tiles ticam ali,
   como hoje. Escrita de bloco, tile ou entidade numa regiao elegivel por um tile em serie suja o lote dela (secao 3 do
   plano).
3. Fim do laco (`fimLaco`): (teste) `injetar quebrar`; os lotes sujos sao marcados; **fecha a vez do orcamento**
   (`GanchosOrcamento.fimLaco`, idempotente: o tempo dos lotes nao cai na conta da ultima regiao em serie); foto dos
   invariantes; `Ordenada.rodar`: para cada lote limpo, contexto "lote R" aberto (as guardas sabem a regiao; os pontos "A"
   vao para o lote), e cada tile com a reconferencia (nao invalidado, com mundo) e a foto por tile do passo 3; confere os
   invariantes da fase; a fase vira FECHADA (o portao nao segura mais, como depois da barreira); `Juncao.juntar`;
   politica.
4. Os tiles do lote nao passam pelo gancho do orcamento, pelo `tickTimer` do Spigot nem pelo `tilesTicked` (Timings e
   Opis nao medem os tiles da fase: so medicao, secao 8 do plano). O vigia marca cada tile do lote enquanto ele roda.

Regras herdadas do plano: depois de um tile que lanca, o resto do lote nao roda e os lotes seguintes ficam para a juncao
(em serie); depois da primeira violacao de guarda do tick, idem; lote sujo roda inteiro em serie na juncao, com a
**reconferencia forte** (o tile ainda e o do chunk naquela posicao, lido no mapa do chunk, sem criar tile).

### 9.3 Os pontos adiados (secao 4 do plano, itens "A")

| Ponto | Metodo original chamado na juncao |
|---|---|
| evento de bloco (WS:1256) | `addBlockEvent` (com a deduplicacao dele) |
| ticks agendados (WS:596, WS:643) | `scheduleBlockUpdateWithPriority`, `func_147446_b` (o id do tick nasce em serie) |
| os 11 metodos `void` que percorrem `worldAccesses` (W:999 e familia) | o metodo inteiro: `markBlockForUpdate`, `markBlockRangeForRenderUpdate`, `func_147479_m`, `playSoundAtEntity`, `playSoundToNearExcept` (com o evento Forge deles), `playSoundEffect`, `playRecord`, `spawnParticle`, `playBroadcastSound`, `playAuxSFXAtEntity`, `destroyBlockInWorldPartially` |
| `loadChunk` com o chunk presente (CPS:174, "nao descarregar") | `loadChunk` (tira o chunk da fila de descarga); com o chunk ausente ou carga assincrona continua proibido. Operacao nova das guardas: `nao_descarregar` |

O patch e `if (Paralelo.LIGADO && GanchosAdiados.x(this, ...)) return;` (no `loadChunk`, `return` do chunk presente, sem
variavel local nova). Sem lote aberto (modo sombra, laco em serie, juncao) o gancho conta como no passo 3 e devolve falso.

**Mixins antes do gancho** (classes finais do passo 3): o akashicmixer poe "enter" no comeco dos tres metodos de som e
"exit" antes de cada `return`; o hodgepodge poe "increment"/"decrement" do contador de recursao no
`scheduleBlockUpdateWithPriority`, tambem em cada `return`. Adiar roda esses pares uma vez a mais, vazios; a juncao roda
de novo, com o corpo. Contadores e contexto em pares, sem efeito no mundo. Conferido de novo no dump do passo 4 (secao
9.9).

Outros pontos do passo: `callEvent` do Bukkit sem ouvinte, com lote aberto e evento sincrono, volta antes do
`synchronized` (efeito igual: o `fireEvent` nao teria ninguem a chamar); com ouvinte, violacao e o evento roda.
`EventBus.post` e sorteio no `world.rand` dentro do lote: violacao (so guarda, como no passo 3).

### 9.4 Juncao: nada perdido, nada duplicado

Para cada lote, na ordem da chave (a menor chave de secao entre os tiles dele): (1) aplica os adiados do lote, na ordem
da anotacao; (2) roda em serie o resto que nao rodou (lote sujo ou que sobrou), com a reconferencia forte e sem contexto
(efeitos diretos). Os adiados de um lote vem antes do resto em serie do mesmo lote, porque o que rodou na fase veio antes
no laco: a ordem dentro da regiao fica a do laco. Entre regioes a ordem muda (o plano aceita, secao 8).

Um adiado que lanca vira falha e os seguintes sao aplicados. Um tile que lanca no resto em serie vira falha e o resto
daquele lote nao roda. Lote que terminou com erro, abortado ou com a thread morta nao tem resto em serie (os dois
ultimos so existem no passo 6). Chamar a juncao duas vezes, ou a emergencia depois dela, nao repete nada (cursores).

**Erro no nosso codigo** no despacho: os tiles ja despachados rodam em serie no fim do laco, uma vez (`emergencia`), e os
que faltam ficam no laco original. Erro nosso na fase: idem, a partir dos cursores. Fase esquecida em MONTANDO (um tile
em serie lancou e o laco saiu sem `fimLaco`): os lotes sao descartados no `abrir` seguinte; os tiles deles nao ticam
naquele tick, como os tiles depois do erro no original.

### 9.5 Politica (secao 9 do plano)

Falha (tile, adiado) segue `ao_falhar`; violacao de guarda ou invariante da fase quebrado segue `ao_violar`. `parar`
(padrao): o `fimLaco` lanca um `ReportedException` com o crash-report ("Ticking block entity" com os dados do tile, ou
"violacao na fase"), pelo caminho de crash de hoje (crash-report e parada que salva). `rebaixar`: a dimensao fica em
serie ate o proximo boot (o `estado` diz o motivo). Qualquer valor que nao seja `rebaixar` escrito por extenso para.
Se o crash-report nao puder ser montado (o `CrashReport.makeCrashReport` lancar), o `parar` vale assim mesmo: o `fimLaco`
lanca um `RuntimeException` simples com a mesma causa (revisao do passo 4, m1; antes a falha virava "erro nosso" e a
parada era engolida).

### 9.6 Por que o modo sombra continua sem mudar o jogo

O codigo que muda o jogo neste modo fica so em `OrdenadaJogo` e `GanchosAdiados`. O `TesteParaleloBytecode` confere: o
`despachar` so devolve falso ou o resultado de `OrdenadaJogo.despachar`; `GanchosParalelo` so chama `despachar`,
`novoTick` e `fimDoLaco` de `OrdenadaJogo` logo depois de testar o campo `ordenada` (escrito so no `abrir`, a partir do
modo do config); so `OrdenadaJogo` abre um lote (`loteDaVez` nao nulo, `Guardas.loteAberto` verdadeiro); cada "verdadeiro"
de `GanchosAdiados` vem depois de `Lote.adiar`; o "verdadeiro" do `callEvent` so depois de ler `Guardas.loteAberto`; as
chamadas ao jogo dessas duas classes estao numa lista revisada; os adaptadores do sombra continuam so lendo.

### 9.7 `injetar quebrar` (teste)

`hoshie paralelo injetar quebrar [x y z]`, so com `-Dhoshiestar.paralelo.teste=true`. No proximo tick com lotes, no fim do
laco e antes de os lotes rodarem (o tile ja foi despachado), a thread do servidor quebra em serie o tile pedido (ou o
primeiro bau com itens dos lotes) com `func_147480_a(x, y, z, false)`: o conteudo cai no chao, o bloco do bau nao. A
escrita suja o lote; o tile invalidado e pulado pela reconferencia. O log diz o que aconteceu ("foi pulado pela
reconferencia (nao ticou)", lote sujo, itens que cairam) e o `estado` tambem.

### 9.8 Comando e painel

`hoshie paralelo estado` em sombra_ordenada mostra, a mais: lotes e tiles do ultimo tick e somados, tempo da fase por tick
com lotes (lotes e juncao separados), adiados aplicados, lotes e tiles em serie na juncao, lotes sujos, pulados na
reconferencia, barrados pelo firewall no despacho, falhas, invariantes da fase, emergencias, lotes descartados e o
ultimo `injetar`.

### 9.9 Testes

- `TesteJuncao` (JDK 21; antes da decisao 51 rodava em JDK 8 e 21): mundo falso com inventarios, chao, fila de eventos com a deduplicacao do `addBlockEvent`,
  ticks agendados com o "primeiro vence" do original e sons. Casos (molde dos casos adversarios do orcamento; cada um
  confere a contagem de itens antes e depois, nenhum tile duas vezes, nenhum adiado duas vezes): todos limpos (igual ao
  tick em serie); deduplicacao; lote sujo antes da fase; tile quebrado depois do despacho; invalido sem sujar; tile
  substituido por outro objeto (pulado so no lote em serie); excecao no meio (antes, depois do movimento, depois dos
  adiados), no primeiro e no ultimo item, num lote sujo, ao aplicar um adiado; violacao; ordem por chave; reentrada;
  erro nosso no meio e antes; fechos `MORREU`, `ABORTADO` e lote nao fechado; lote vazio; lote sujo no meio (ordem
  dentro da regiao); ordem independente da thread (60 ordens sorteadas); diferencial sorteado contra o tick em serie (400
  mundos); politica. Prova dos testes: sete defeitos postos a mao no nucleo (cursor de item e de adiado, adiados depois do
  resto, resto so pelo fecho, violacao que nao para, sem reconferencia, sem reconferencia forte), todos pegos.
- `TesteCongelar` (com e sem a propriedade): `injetar quebrar` so existe com ela; pedido anotado, tirado uma vez,
  devolvido.
- `TesteRecusas`: `sombra_ordenada` aceito com a parada ligada, recusado sem ela; `paralelo` ainda nao implementado.
- `TesteParaleloBytecode`: as conferencias da secao 9.6, mais as de antes.
- `TesteBytecodeFinal` no dump do jar deste passo (resultado abaixo).
- Revisao do passo 4 (I1: nenhum teste pegava defeito nos adaptadores do jogo). `TesteAdiadosJogo` (ligado e desligado) e
  `TesteFaseJogo`, em `src/test/paralelo/jogo/`, rodam contra as classes REAIS do build rapido e as bibliotecas do
  servidor (`HOSHIE_LIBS`), sem subir o servidor; objetos do jogo criados sem construtor, so com os campos que os metodos
  tocam. `TesteAdiadosJogo`: os 15 pontos adiados chamados pelos metodos do jogo (inclusive `playSoundAtEntity` e
  `playSoundToNearExcept`, com o barramento do Forge de verdade), fase fechada (referencia) contra lote aberto + juncao:
  avisos na ordem e com os mesmos argumentos, eventos de bloco deduplicados, ticks agendados (o primeiro vence; chunk
  ausente diferencia `scheduleBlockUpdate` de `func_147446_b`), saida da fila de descarga, outra thread nunca adia;
  `callEvent` sem ouvinte (volta sem o monitor), com ouvinte (espera o monitor e chama o ouvinte), assincrono (nao e pulado:
  o original recusa) e sem lote; desligado, tudo roda na hora mesmo com o lote aberto. `TesteFaseJogo`: `OrdenadaJogo` de
  ponta a ponta com um firewall falso (`com.akashic.worldfirewall.WorldMutationGuard`, so no classpath do teste):
  despacho, reconferencia fraca (invalido, sem mundo) e forte (outro objeto no chunk, chunk fora do mapa, sem pedir carga),
  lote sujo, ordem por chave, emergencia, fase esquecida, violacao e excecao de tile com `parar`, e o `parar` chegando ao
  jogo pelo `GanchosParalelo.fimLaco` mesmo sem crash-report. Prova: `src/test/paralelo/mutacoes-jogo.py` (22 defeitos
  postos de proposito nos adaptadores, um por vez; todos pegos; uns 4 min). Sem o build rapido ou sem `HOSHIE_LIBS`, o
  script pula os dois com aviso.

### 9.11 Desvios do plano e limites conhecidos (revisao do passo 4)

- `tilesTicked` nao e somado na juncao (plano, secao 4): os tiles dos lotes nao entram nessa conta do vanilla.
- Os invariantes da fase sao conferidos depois dos lotes, nao no fim da juncao (plano, secao 3).
- `rebaixar` registra o motivo, mas nao o conteudo do tile que falhou (plano, secao 9).
- `hoshie paralelo modo` ainda nao muda nada e diz "modo efetivo: nenhum", embora o `sombra_ordenada` ja mude o tick.
- A reconferencia antes do tick nao repete o `blockExists` do laco: no lote limpo confere so `isInvalid` e o mundo (o que
  o plano pede). Descarregar um chunk so poe os tiles numa fila (`Chunk.onChunkUnload`), nao os invalida nem suja o lote;
  um chunk descarregado na hora por um tile em serie, entre o despacho e o lote, deixaria o tile ticar, e o laco original
  o pularia. Leitura de codigo; nao visto no jogo.
- `worldAccesses` tem 12 metodos que o percorrem; 11 tem guarda. Faltam `World.setLightValue` (grava luz e avisa direto) e
  `func_147450_X`. Nenhuma classe da onda 1 chega neles; precisam de guarda antes de liberar classe que mexa em luz
  (fornalha).
- Emergencia por erro nosso no despacho: os tiles seguintes da mesma regiao ticam no laco ANTES dos ja despachados, que so
  ticam no fim do laco (a ordem dentro da regiao inverte). Nao importa para a onda 1; importa para o funil.
- `injetar quebrar` diz "foi pulado" quando QUALQUER tile do lote foi pulado depois da quebra, e "N itens cairam no chao"
  e a contagem de dentro do tile antes da quebra: os dois sao indicacao, nao medida do tile alvo.

### 9.10 Resultado no modpack (2026-11-27, carga sintetica: indicacao)

Copia nova de `prepare-test-env.sh` (`degrauB/p4/copia`), 127.0.0.1, modo offline; mundo base copiado para a copia a cada
boot (a base nunca e alterada: e o backup); todos os boots parados com `stop`, nenhum `kill`. Tres ilhas longe do spawn,
cada uma mantida carregada por um bot parado; so a ilha A fica elegivel (as outras tem tiles de mod gerados ou tiles na
borda da area carregada; tentei limpar e nao deu), entao ha um lote por tick, com 12 tiles (os 6 da mini-base e 6 abaixo
de y = 0, na camada funda do AkashicBellow, que as ferramentas de mundo nao leem).

- **Classes finais** (boot com dump do jar deste passo): `TesteBytecodeFinal` 37/37; nos tres metodos de som e no
  `scheduleBlockUpdateWithPriority` o "exit"/"decrement" dos mixins aparece tambem antes do `return` novo.
- **Desligado x sombra_ordenada** (D4 x O4, congelados no tick 48432): mini-bases das tres ilhas 0 diferencas; chunks da
  ilha A (a do lote) 0 diferencas; montagem do spawn (707 posicoes) 1 diferenca, no funil da montagem hostil
  (`TransferCooldown`). Esse funil fica numa regiao em serie e o valor dele muda de boot para boot em todo modo com o
  recurso ligado (2 e 3 em duas execucoes sombra_ordenada, 8 em sombra) e tambem com **so o orcamento ligado** em modo
  medir e o paralelo desligado (5); fica igual (4) nas duas execucoes sem `hoshiestar.yml`. Entao a variacao vem com o
  orcamento, nao dos lotes nem da juncao (mecanismo nao verificado). O resto do mundo varia como entre duas execucoes desligadas (D4 x D4b: 40 diferencas; D4 x O4: 47;
  cristais, blocos de mod no chao, idade de itens e entidades).
- **Contadores** (O4, ~3.650 ticks com lote): falhas 0, invariantes 0, "seria ilegal" 0, erros nossos 0, emergencias 0;
  adiados aplicados 183 (eventos do bau de ender); fase 0,09 ms por tick com lote (lotes 0,05, juncao 0,02).
- **Conservacao**: itens das tres ilhas iguais na base, depois de O4 (parado com `stop`) e depois de religar (O4b, a
  partir do mundo salvo de O4).
- **`injetar quebrar`** (O4b): bau com 5 lingotes, ja despachado; quebrado em serie; lote sujo, rodou em serie na juncao
  (12 tiles); o bau foi o unico pulado pela reconferencia (nao ticou); os 5 lingotes no chao; contagem das ilhas igual.

## 10. Modo paralelo (passo 6 do plano)

Com `paralelo.ligado: true`, `modo: paralelo`, `parada.ligado: true` (decisao 38c), `chunkmap.cache4Seguro: true` (decisao
39b) e o recurso aceito no boot, a classificacao e o despacho sao os do `sombra_ordenada` (secao 9). A diferenca: depois do
laco de tiles, quem tica os lotes sao as **threads de regiao** (`threads`, padrao 3; "Hoshiestar Regiao #i", `daemon`),
ao mesmo tempo; a thread do servidor **nao pega lote**: espera na barreira e atende os pedidos delegados. Depois, a
juncao e a politica sao as mesmas do `sombra_ordenada`. Com `classes` vazio a fase roda vazia (passa pela barreira sem
acordar ninguem).

Termos novos: *guarda em modo ativo* = a guarda deixa de so contar e passa a agir; *pedido delegado* = a thread de regiao
nao roda a operacao proibida: entrega para a thread do servidor rodar e espera o resultado; *portao* = onde uma thread que
nao e a do servidor nem de regiao espera a barreira passar; *monitor* = a trava de um bloco `synchronized`.

### 10.1 Classes

| Classe | Papel | Minecraft? |
|---|---|---|
| `Jogo` (interface) | o que a fase pede ao jogo: log, o monitor do gerenciador de plugins, fechar a vez do orcamento, entregar o tempo de um lote, foto dos invariantes, marca do vigia, "sou a thread principal?" (estilo `orcamento/Jogo.java`) | nao |
| `FaseParalela` | liga `Barreira` + `Lote` + `Guardas`: `abrir`, `rodar`, `fechar` (thread do servidor); `guarda`, `leituraForaDoDono`, `delegar`, portao (qualquer thread); `parar` (parada do servidor); sinais | nao |
| `Diagnostico` | so com a propriedade de teste: que threads de fora chegam a cada guarda | nao |
| `ParaleloJogo` | o `Jogo` de verdade, a fase do servidor, o tick de um tile numa thread de regiao, os `injetar` de teste | sim |
| `Delegados` | a segunda chamada de cada patch: o pedido delegado cuja operacao e o proprio metodo original (uma classe `Op...` por metodo) | sim |

Como a `FaseParalela` nao cita o Minecraft, os casos do nucleo (passo 5) rodam de novo com as classes que o servidor usa de
verdade e um jogo falso (`TesteFaseParalela`, secao 10.9).

### 10.2 O tick, passo a passo

1. `abrir` (antes do laco, W:2533): classificacao (igual); `FaseParalela.abrir`: confere o monitor do gerenciador de
   plugins e abre a barreira (MONTANDO). **Recusou** (parada em curso, thread de regiao morta, monitor ausente ou trocado):
   nada e despachado neste tick; tudo em serie, com as guardas contando como no modo sombra; o `estado` diz "paralelo SEM
   FASE neste tick" e o motivo.
2. Laco original: despacho para os lotes, como no `sombra_ordenada` (com a pergunta ao firewall). Escrita em serie numa
   regiao elegivel suja o lote dela.
3. Fim do laco (`fimLaco`, W:2594), `FaseParalela.rodar`: fecha a vez do orcamento (`GanchosOrcamento.fimLaco`); foto dos
   invariantes; marca do vigia "fase paralela, N lote(s)" (`Marcas.tile`); `Guardas.fase = RODANDO`; `Barreira.rodar`
   publica os lotes limpos (os mais caros primeiro: o custo e o da regiao no orcamento) e so volta com todos fechados;
   `Guardas.fase = FECHADA` (num `finally`); foto de novo, comparada com a primeira so se nenhuma escrita de fora anotou
   a hora depois de 1 s antes da foto "antes", a fase nao foi abortada (nem a regra de parada chamada) e a fase do servidor
   nao foi criada nesse mesmo segundo (secao 10.12); o tempo de cada lote, medido na thread de regiao, vai para a
   conta da regiao no orcamento (`Nucleo.tempoDeLote`, so a thread do servidor). Lote que ja chegou sujo nao e publicado.
4. Juncao (`Juncao.juntar`) e politica (`ao_falhar`, `ao_violar`), como na secao 9. Cada pedido delegado da fase e uma
   violacao e vai ao log com a operacao, a posicao, **as duas regioes** (a do lote e a do alvo), o tile da vez, a thread
   de regiao, a thread em que a operacao rodou e o valor de `isPrimaryThread()` nela, e a pilha de quem pediu.
5. `FaseParalela.fechar` (num `finally`): a barreira volta a FECHADA.

A espera de teste do orcamento (`hoshie regioes teste`) e paga uma vez por lote, na thread de regiao. O tile de lote nao
passa pelo gancho do orcamento, pelo `tickTimer` do Spigot nem pelo `tilesTicked` (como no `sombra_ordenada`).

### 10.3 Guardas em modo ativo

A decisao continua sendo a de `Guardas.decidir` (secao 8.2). So com `Guardas.fase == RODANDO` (valor que so a
`FaseParalela.rodar` escreve, em volta da barreira) a guarda age:

| Quem chega a guarda com a fase rodando | O que acontece |
|---|---|
| Thread de regiao, operacao permitida no proprio dono (leitura, `func_147453_f`, `markTileEntityChunkModified`) | segue na propria thread |
| Thread de regiao, ponto adiado (os 15 da secao 9.3) | anota no lote **da propria thread** |
| Thread de regiao, operacao proibida ou fora do dono | **pedido delegado**: a guarda devolve verdadeiro e o patch volta com o que `Delegados` devolver. O metodo original roda na thread do servidor, com os outros trabalhadores parados entre dois tiles |
| Thread do servidor (so roda codigo de jogo na fase quando atende um pedido) | passa direto por todas as guardas |
| Outra thread, em escrita, carga de chunk, ponto adiado ou salvamento | **portao**: espera a barreira e segue |
| Thread de E/S de chunks do Forge | nao espera (secao 10.6) |

Os patches ficaram no formato `if (Paralelo.LIGADO && Guarda.x(this, ...)) return Delegados.x(this, ...);` (para metodo
`void`, `{ Delegados.x(...); return; }`). Fora do modo paralelo toda guarda devolve falso: o metodo original roda ali
mesmo, como antes (conferido no `TesteParaleloBytecode`: `true` so sai da camada ativa, e a camada ativa so e alcancada
depois do teste `fase == RODANDO`).

- **Leitura** (`getBlock`, `getTileEntity`): conferida 1 a cada `leitura_amostra` leituras do lote (0 = nenhuma; com a
  propriedade de teste, todas). Leitura fora do dono vista = pedido delegado (a leitura roda na thread do servidor).
- **Evento do Bukkit** (`callEvent`): sincrono e sem ouvinte volta sem entrar no `synchronized`. Com ouvinte, assincrono ou
  com a lista ilegivel: o `callEvent` roda na thread do servidor. **Nenhum ouvinte de plugin roda em thread de regiao**
  (decisao 38f). `EventBus.post` do Forge: sempre delegado.
- **O que o pedido suja:** operacao com posicao suja o lote da regiao alvo (ele para no fim do tile corrente e o resto
  roda em serie na juncao). Operacao sem posicao (evento, salvamento, lista de tiles) ou em outro mundo suja **todos** os
  outros lotes da fase: o codigo de terceiros que roda nela pode escrever em qualquer regiao.
- **Monitor (decisao 39f):** `Barreira.pedir` e `Barreira.portao` tem um ponto de chamada cada (`FaseParalela.delegar` e
  `FaseParalela.esperarNoPortao`), e os dois passam sempre o monitor do gerenciador de plugins: o objeto que
  `Bukkit.getPluginManager()` devolve, que tem de ser um `SimplePluginManager` (e o `this` do `synchronized` do
  `callEvent`). Sem ele, ou se ele for trocado depois da primeira fase, a fase nao abre. **A thread do servidor nao segura
  esse monitor enquanto a operacao delegada roda** (revisao do passo 6, I2; secao 6.4): passa por ele antes e depois. So o
  `callEvent` delegado fica dentro dele, porque o proprio `callEvent` o toma, como em serie.
- **Contexto por thread (revisao do passo 4, m10):** o contexto de uma thread de regiao e o `Lote` que ela esta ticando
  (`ThreadRegiao.trabalhoDaVez()`): regiao, cache "secao -> regiao", contador de leituras e adiados ficam no lote. Os
  campos de um valor so (`GanchosParalelo.loteDaVez`, `Guardas.regiaoAberta`/`loteAberto`, `Registro.tileDaVez`, as fotos
  por tile, o cache de regiao de `GanchosParalelo`, o `Painel`) continuam sendo so da thread do servidor; nenhum caminho
  de thread de regiao os le ou escreve (conferido no bytecode).

### 10.4 Juncao e politica: o que mudou

- **Lote sem fecho nao e tocado** (m10): a juncao le o `Fecho` antes de qualquer campo do lote. E a escrita do fecho, feita
  pelo trabalhador depois da ultima escrita dele no lote, que da a thread do servidor a visao do que ele escreveu.
- **Adiados com limite** (m10): a juncao aplica os adiados que o lote tinha na entrada; se um adiado aplicado anotar outro
  (contexto aberto por engano), os novos nao sao aplicados e vira falha, em vez de a thread do servidor nunca sair.
- **Fase abortada** (parada do servidor): a juncao so aplica os adiados do que rodou; nenhum tile roda mais, nem o resto
  de lote sujo, nem o lote que sobrou sem comecar.
- **O `parar` nao some mais** (revisao 2 do passo 4, n1): o que o fim do laco apurou (falha, violacao, invariante) fica em
  campos simples antes de qualquer texto ou log; a decisao sai deles. O `toString` de uma excecao de terceiros nao e mais
  chamado sem protecao (`Juncao.texto`), o log da falha tem `try` proprio, e se o texto do motivo ou o crash-report nao
  puderem ser montados o `parar` sai com uma excecao simples. Vale para `sombra_ordenada` e `paralelo`.
- **Erro nosso com lotes publicados e sem a fase de volta** (por exemplo falta de memoria dentro da barreira): nao se sabe
  se ha thread de regiao dentro de um lote; nada roda em serie (seria o mesmo tile em duas threads) e o servidor para,
  qualquer que seja a politica.
- Uma excecao num tile de lote segue sempre `ao_falhar`. O ramo `removeErroringTileEntities` do Forge (apagar o bloco e
  seguir) so vale para tile em serie, no `catch` do laco original.

### 10.5 Parada com a fase aberta (secao 7 do plano)

Patch no comeco de `MinecraftServer.stopServer` (MS:561), antes de os plugins serem desligados e de qualquer salvamento:
`GanchosParalelo.antesDeParar()` -> `FaseParalela.parar(10 s)`. E um segundo ponto, da revisao do passo 6 (I1): em
`org.spigotmc.RestartCommand.restart`, no ramo "o script de reinicio existe", antes de os jogadores serem expulsos:
`GanchosParalelo.antesDeReiniciar()`, que chama a mesma regra quando a thread nao e a do servidor.

| Quem chama `stopServer` | O que acontece |
|---|---|
| A thread do servidor (`stop`, crash) | nunca ha fase rodando. Fase esquecida em MONTANDO e descartada sem esperar ninguem; as threads de regiao acabam |
| O gancho de desligamento com a parada ligada (SIGTERM, caso normal) | o gancho pede ao laco que pare e espera; o laco termina o tick com a fase inteira e a thread do servidor salva (caso de cima) |
| Outra thread com a fase rodando (o gancho desistiu de esperar o laco; o vigia do Spigot pediu a saida) | **fase abortada**: ninguem pega outro tile, nenhuma fase nova abre, os pedidos pendentes ainda sao atendidos. Espera os trabalhadores ate **10 s** (prazo fixo). Depois segue e salva. Se algum continua no meio de um tile, o log (e a saida de erro) lista "CONSERVACAO SUSPEITA so nestas regioes", com o tile (decisao 38d) |

Thread de regiao que nao acabou no prazo mas nao estava no meio de um tile (sem lote aberto, ou parada entre dois tiles)
**nao** e regiao suspeita (aviso do passo 5). Os 10 s contam dentro de `parada.espera_salvar_segundos` (quem chama ja e o
dono do salvamento); a `MaquinaDeParada` nao foi alterada. **Com `parada.espera_salvar_segundos` pequeno (perto de 10)
a espera do aborto pode comer o tempo do salvamento**, que a parada corta no fim do prazo; o padrao (600) tem folga. O
`estado` mostra o prazo e o que a ultima parada achou.

**Por que o reinicio pelo script tambem chama a regra (I1).** O vigia do Spigot ("Spigot Watchdog Thread") so olha a
thread do servidor, que na fase esta parada na barreira. Com `restart-on-crash` ligado e o arquivo de `restart-script`
existindo, ele chama `RestartCommand.restart()` na propria thread, e esse metodo **expulsa os jogadores antes de pedir a
saida da JVM**. A expulsao acaba em `World.removeEntity`, que e guardado: thread de fora, fase rodando, portao. Sem a
chamada nova, o vigia ficava no portao ate o tile preso acordar (medido pelo revisor: 122 s com `dormir 150000`), e com um
tile que nao acorda a JVM nao saia. Sem script o vigia so pede a saida, e o `stopServer` do gancho ja aplicava a regra.

**O prazo de 10 s e um so.** A primeira chamada da regra marca o limite; as seguintes (o `stopServer` do gancho depois do
vigia, ou as duas ao mesmo tempo) so esperam o que resta dele, mas tiram a foto de novo e repetem a lista de suspeitas no
log e no console: e a chamada do `stopServer` que vem logo antes do salvamento. Depois da primeira chamada nenhuma fase
abre mais, mesmo que ela chegue antes da primeira fase do boot (menor M1 da revisao).

**Thread do servidor presa numa operacao delegada (I2).** A regra espera os 10 s (quem pediu esta "pedindo", no meio do
tile) e segue; o monitor do gerenciador de plugins esta livre, entao `disablePlugins()` e o salvamento andam, como em
serie. A lista de suspeitas ganha uma linha a mais: "thread do servidor no meio de uma operacao delegada que nao voltou",
com a operacao, a posicao e a **regiao alvo** (e la que ela esta escrevendo; a de quem pediu ja esta na lista). Se o que
esta preso e o `callEvent` delegado (um ouvinte de plugin que nao volta), a thread do servidor segura o monitor e o
`stopServer` espera em `disablePlugins()`: e o que ja acontece em serie quando a thread principal trava dentro de um
ouvinte.

### 10.6 Thread de E/S de chunks e outras threads do servidor (decisao 41d)

Leitura de codigo: o estagio 1 da carga assincrona (`ChunkIOProvider.callStage1` -> `AnvilChunkLoader.loadChunk__Async` ->
`readChunkFromNBT`) so monta um chunk que ainda nao foi publicado (blocos, luz, biomas); tiles, entidades e ticks
agendados sao do estagio 2, que roda na thread do servidor. No jar final do modpack o `readChunkFromNBT` e trocado pelo
ChunkAPI (`DataRegistryImpl.readChunkFromNBT`), que nao foi lido ate o fim. A thread do servidor pode esperar essa thread
(`AsynchronousExecutor.Task.initSync`, quando pede em serie um chunk cuja carga assincrona ja comecou). Por isso, se uma
thread "Chunk I/O Executor Thread-N" chegar a uma guarda com a fase rodando, ela **nao espera no portao** (as duas ficariam
presas): passa, conta, registra a pilha da primeira vez e levanta um sinal (a dimensao fica em sombra por `sinal_ticks`).
O resultado medido no modpack esta na secao 10.10.

### 10.7 `injetar` (teste, so com `-Dhoshiestar.paralelo.teste=true`)

| Comando | O que faz |
|---|---|
| `injetar erro` | o primeiro tile de lote ticado por uma thread de regiao lanca uma excecao |
| `injetar erro_serie` | com lotes ja montados, o laco em serie lanca (`ReportedException` "Ticking block entity") da linha do despacho, fora do `try` do laco (o ramo `removeErroringTileEntities` nao a engole); se nenhum tile em serie vier depois do despacho naquele tick, lanca no fim do laco, antes da fase. A fase fica em MONTANDO |
| `injetar escrever` | um tile de lote chama `setBlockMetadataWithNotify` num bloco carregado de outra regiao (o spawn), com o metadado que ja esta la: o mundo nao muda |
| `injetar carregar` | um tile de lote chama `loadChunk` de um chunk nao carregado, 40 chunks ao lado |
| `injetar dormir <ms>` | um tile de lote dorme na thread de regiao |
| `injetar prender <ms>` | (revisao do passo 6, I2) um tile de lote faz um pedido delegado (contado como carga de chunk, 40 chunks ao lado) cuja operacao nao mexe no mundo e fica presa `<ms>` na thread do servidor |
| `injetar quebrar [x y z]` | secao 9.7 |

### 10.8 Comando e painel

`hoshie paralelo estado` no modo paralelo mostra, alem das linhas do `sombra_ordenada`: threads de regiao e o estado de
cada uma; fases (vazias, esquecidas em MONTANDO); lotes publicados; threads acordadas; espera da thread do servidor na
barreira (media e pior); despejos; threads mortas; fases abortadas; pedidos delegados; esperas no portao (e pela excecao
do monitor); threads de E/S de chunks vistas numa guarda; adiados anotados por thread de regiao; leituras conferidas; o
prazo da parada e o que a ultima parada achou; e a linha das fotos (secao 10.12): `fotos dos invariantes: fases sem
conferencia N; diferencas descontadas N; escritas de fora (hora anotada) N`. Com a propriedade de teste: as threads de
fora vistas em cada guarda. Enquanto nenhuma fase abriu, o `estado` so diz "fase paralela: nenhuma fase abriu ainda" (sem
essas linhas).
`hoshie paralelo modo` continua so informando (a troca de modo em execucao nao foi feita).

Sinais novos (a dimensao fica em sombra por `sinal_ticks`): espera da barreira acima do aviso (um despejo ou mais na
fase); thread de E/S de chunks numa guarda com a fase rodando; `callEvent` num gerenciador de plugins que nao e o do
monitor declarado.

### 10.9 Testes

- `TesteFaseParalela` (sem Minecraft; JDK 21 (antes da decisao 51, JDK 8 e 21); dose curta com `--rapido`): os casos do nucleo do passo 5 repetidos com
  `FaseParalela`, `Lote`, `Juncao` e `Guardas`, com um jogo falso atras da interface `Jogo`. As chamadas as guardas sao
  feitas como os patches fazem (a guarda e, se ela mandar, o pedido com "o metodo original"). Casos: fase vazia (nenhuma
  thread acordada, vez do orcamento fechada, marca do vigia); cada tile exatamente uma vez com 1 a 4 threads (ordem
  interna, uma thread por lote, a fase so termina com todos, tempo entregue pela thread do servidor); ordem de pega pelo
  custo; adiados no lote da propria thread; leituras (amostra 0, 64 e todas; cache de regiao por lote com 4 threads); erro
  num tile; tile que dorme (um despejo por fatia, ninguem interrompido, sinal); pedido delegado (roda na thread do
  servidor com `isPrimaryThread` verdadeiro, nunca junto com outro trabalhador, suja o lote alvo, excecao devolvida, tres
  juntos por ordem de chave, aninhado, espera longa, sem posicao suja todos, trabalhador sem monitor pelo
  `ThreadMXBean`); portao (thread estranha espera a barreira; com o monitor e um pedido delegado; fase que nao abre sem
  monitor ou com monitor trocado; thread de E/S de chunks); invariante quebrado com e sem pedido; lote sujo antes da
  fase; tempo e espera de teste; erro nosso antes de publicar e depois da barreira; parada na thread do servidor (fase em
  MONTANDO, prazo zero: thread sem lote nao e suspeita), parada de outra thread com todos parando e com um trabalhador
  preso (volta no prazo, so a regiao dele e suspeita). **Nao montado:** a morte de uma thread de regiao (o `Lote` nao
  deixa nada escapar de `ticar` e o relogio da fase e so `System.nanoTime()`); fica coberta pelo `TesteNucleoCasos` e pelo
  fecho MORREU do `TesteJuncao`.
- `TesteParaleloJogo` (classes REAIS do build rapido, com `-Dhoshiestar.paralelo.teste=true`): threads de regiao ticando
  lotes despachados pelo `OrdenadaJogo`; adiados (`playRecord`, `addBlockEvent`) anotados na thread de regiao e aplicados
  na juncao; pedidos delegados pelos metodos de verdade (`markTileEntityChunkModified`, `getTileEntity`, sorteio no
  `world.rand`, `EventBus.post`, `callEvent` com ouvinte: o ouvinte roda na thread do servidor e dentro do monitor;
  `loadChunk` presente e ausente); o `parar` com excecao de `toString` quebrado, nos modos `paralelo` e `sombra_ordenada`
  (n1); `rebaixar`; `injetar dormir`, `erro` e `erro_serie` (a fase em MONTANDO nao segura a parada); parada de outra
  thread com um trabalhador preso (espera os 10 s e segue; so a regiao dele e suspeita).
- `TesteJuncao`: lote sem fecho nao e tocado; adiado que anota outro na juncao (m10).
- `TesteFaseJogo` e `TesteAdiadosJogo`: os 12 pontos da revisao 2 do passo 4 (n2) ganharam caso (firewall com o mundo do
  laco, firewall ilegivel, invariante da fase, erro nosso dentro da fase, `rebaixar`, contexto do tile no lote,
  emergencia com a fase fechada, efeito com jogador, `callEvent` no modo sombra, de thread estranha e com lista ilegivel).
- `TesteParaleloBytecode`: as provas da secao 10.3 (toda entrada na camada ativa depois de `fase == RODANDO`; `true` so
  sai da camada ativa; so `FaseParalela.rodar` escreve RODANDO; um ponto de chamada de `pedir` e um de `portao`, com o
  campo `monitor`; nada do contexto da thread do servidor nos caminhos de thread de regiao; cache de regiao so em campos
  do `Lote`; lista revisada do que `ParaleloJogo`, `Delegados` e as operacoes chamam no jogo; a marca do vigia so no ramo
  da thread do servidor; o relogio da fase e so `System.nanoTime()`).
- `TesteCongelar`, `TesteRecusas`, `TesteParaleloConfig`: os `injetar` novos; `paralelo` aceito com a parada e o H01,
  recusado sem um deles.
- **Da revisao do passo 6** (cada caso falha no codigo de antes): `TesteNucleoCasos`: operacao presa nao segura o monitor
  declarado (outra thread o toma; `encerrar` volta no prazo; o monitor continua livre depois); operacao que toma o monitor
  por dentro com thread estranha chegando ao portao durante ela (sem deadlock); quem passou pelo portao durante a operacao
  segura os trabalhadores ate soltar o monitor. `TesteFaseParalela`: o prazo da parada e um so (a segunda chamada nao
  espera e repete a lista; e, com as duas chamadas ao mesmo tempo, a segunda espera so o resto do prazo da primeira: nem
  volta antes, nem recomeca a contagem); parada antes da primeira fase (nenhuma fase abre); parada com a thread do servidor presa numa
  operacao delegada (monitor livre, a lista cita a operacao e a regiao alvo). `TesteParaleloJogo`: a chamada do
  `RestartCommand` numa thread "Spigot Watchdog Thread" com um trabalhador preso (espera os 10 s; o `World.removeEntity` de
  verdade passa; o `stopServer` seguinte nao espera de novo); carga de chunk delegada presa e o
  `SimplePluginManager.disablePlugins()` de verdade (volta); o diagnostico das tres guardas com a fase fechada.
  `TesteParaleloBytecode`: em `RestartCommand.restart(boolean)` a regra de parada vem depois de `File.isFile`, atras de
  `Paralelo.LIGADO`, uma vez, e antes do primeiro `kickPlayerFromServer`. Mutacoes novas: quatro em `mutacoes-nucleo.py`
  (a operacao dentro do monitor, que e o codigo de antes; sem a passagem antes; excecao desligada antes da operacao; sem a
  passagem final) e P42 a P51 em `mutacoes-jogo.py`.
- **Da correcao do I1 (fork `8773874f` e `faeeae17`, secao 10.12):** `TesteFaseParalela`: thread de fora solta pelo
  portao antes da foto "depois", janela antes de a fase rodar, escrita em curso quando a fase abre, solta numa fase e
  escrevendo na seguinte, fase abortada, parada depois da barreira, e controles que mostram que a conferencia ainda
  acusa sem escrita de fora recente; o aviso, o limite dele e a margem da criacao da fase (m-C). `TesteParaleloJogo`: o
  `WorldServer.func_147446_b` de verdade chamado de thread de fora (ordem forcada por `Block.getMaterial`); e casos que
  falham sem a hora anotada em `addEntity`, `removeEntity`, `addTileEntity` com a fase fechada, em `naoDescarregar`, sem o
  `&& !fr.abortada` do `OrdenadaJogo` e sem a criacao contada (m-E). Sem teste (revisao do m-A, m1): o `catch` em volta do
  aviso e o zerar do contador de avisos calados (o codigo foi conferido por sonda do revisor).
- O caso "lote que dorme" do `TesteFaseParalela` falhava as vezes na dose rapida no JDK 21 (menor M5 da revisao: o
  primeiro despejo da JVM e lento e engolia duas das tres fatias). Agora ha uma fase de aquecimento, o tile dorme 660 ms e
  o piso da dose rapida e a metade dos despejos esperados.
- **Prova dos testes:** `src/test/paralelo/mutacoes-jogo.py` poe um defeito por vez nos adaptadores e na ligacao e roda
  os testes do mais rapido ao mais lento: 22 do passo 4, os 12 do revisor (n2) e 37 do passo 6 (monitor nulo no pedido e
  no portao, fase que abre sem monitor, cache de regiao compartilhado, pedido que nao suja, lote sujo publicado, preso
  sem lote como suspeito, thread de E/S que espera, adiados de lote sem fecho, adiados sem limite, resto em serie em fase
  abortada, violacao que nao chega a politica, o n1 de volta, ouvinte em thread de regiao, e outros).

### 10.10 Resultado no modpack (2026-11-28, carga sintetica: indicacao)

Copia nova de `prepare-test-env.sh` (`degrauB/p6/copia`), 127.0.0.1, modo offline; o mundo base (as ilhas do passo 4) e
copiado para a copia a cada boot e cada boot parte do mundo salvo pelo anterior (a base nunca e alterada; assim cada boot
tambem prova que o mundo religa). Tres bots parados mantem as ilhas carregadas; so a ilha A e elegivel: **um lote de 12
tiles por tick**. Config da copia: `orcamento` em `medir`, `parada.ligado: true`, `chunkmap.cache4Seguro: true`,
`paralelo.modo: paralelo`, 3 threads, `aquecimento_ticks: 100`, `sinal_ticks: 200`, com
`-Dhoshiestar.paralelo.teste=true` (todas as leituras conferidas). O servidor de teste roda em Java 21.

| Boot | O que | Resultado |
|---|---|---|
| fase vazia (`classes` vazio) | aceito no boot; 8.400 fases em 7 min | todas vazias; nenhuma thread de regiao acordada; pedidos, portao, despejos, mortes, invariantes, "seria ilegal" e erros nossos = 0; espera na barreira 0,001 ms por fase (pior 0,092 ms); `stop`, parada limpa |
| `injetar escrever` + `carregar` (onda 1) | a mesa de encantamento da ilha A, na thread "Hoshiestar Regiao #2", escreve o metadado de um bloco do spawn (outra regiao) e pede a carga de um chunk nao carregado | 2 violacoes no log, cada uma com a operacao, a posicao, a regiao do lote e a regiao alvo, o tile, a pilha de quem pediu e "a operacao rodou na thread 'Server thread' (isPrimaryThread() = true)"; o chunk foi carregado pela thread do servidor; crash-report "Hoshiestar paralelo: violacao na fase" (com a secao do paralelo); parada limpa em 3,7 s |
| `injetar erro` | excecao num tile de lote, na thread de regiao | crash-report "Ticking block entity" com a excecao na causa; parada limpa; partiu do mundo salvo pelo boot anterior (religou) |
| `injetar erro_serie` | um bau de uma regiao em serie lanca com o lote ja montado | o laco sai sem a fase; a fase em MONTANDO nao segurou a parada: salvamento comecou no mesmo segundo e terminou em 3,6 s |
| `injetar dormir 20000` | um tile de lote dorme 20 s | despejos da barreira aos 5,0, 10,0 e 15,0 s, com o tile e a pilha da thread de regiao; ninguem interrompido; o vigia relata o tick lento com a marca da fase; depois, sinal "espera da barreira acima do aviso" (a fase roda vazia por `sinal_ticks`) |
| `stop` com a fase rodando | `dormir 8000` e `stop` no console | o `stop` e lido depois da fase; parada limpa |
| SIGTERM com a fase rodando (parada ligada) | `dormir 8000` e `kill -TERM` | o gancho pede a parada e espera; o laco termina o tick com a fase inteira; a thread do servidor salva (3,2 s) e chega a saida em 15 s; nenhuma fase abortada |
| SIGTERM com trabalhador preso (`espera_laco_segundos: 5`, `dormir 120000`) | o gancho desiste do laco em 5 s e chama `stopServer` | fase abortada; espera os 10 s; "CONSERVACAO SUSPEITA so nestas regioes: regiao 2 ... TileEntityEnchantmentTable em (4010, 4, 4008)"; o salvamento passa pelo portao ("a fase foi abortada"); salvou (15,6 s ao todo) e a JVM saiu com a thread do servidor ainda na barreira |
| vigia do Spigot (prazo de 20 s na copia, `dormir 120000`) | "The server has stopped responding!"; sem script de reinicio, o vigia manda sair | o gancho reconhece o vigia e salva sem esperar o laco; mesma sequencia de cima (15,1 s); regiao 2 listada |
| boot com `parada.ligado: false` | `modo: paralelo` | "RECUSADO no boot ... modo 'paralelo' exige parada.ligado: true"; nenhum gancho roda |

- **Conservacao** (itens nos baus e no chao das tres ilhas, por tipo): igual a base depois de **cada** parada (13 mundos
  salvos), inclusive nos dois em que a regiao da ilha A foi listada como suspeita.
- **Fase com lote** (boot do `dormir`, 1.343 ticks com lote antes da injecao): 0,335 ms por tick com lote (lotes 0,281,
  juncao 0,030), contra 0,09 ms no `sombra_ordenada` (passo 4): com um lote de 12 tiles vanilla, entregar o lote a outra
  thread custa mais do que tica-lo. Espera na barreira 0,098 ms por fase em media, pior 5,7 ms. 67 eventos de bloco do bau
  de ender anotados por threads de regiao e aplicados na juncao. Violacoes, portao, invariantes, falhas e erros nossos = 0.
- **Custo da fase vazia** (JFR de 5 min, servidor quase ocioso, 2.061 amostras da thread do servidor): codigo do paralelo
  em algum quadro em 1,60% das amostras, no topo em 1,21% (a maior parte e a classificacao, que ja existe no modo
  sombra); a fase em si (`FaseParalela`, `Barreira`, `ParaleloJogo`, fim do laco) em 0,29% e 0,19%. Mediana do tick no
  mesmo intervalo: 6,5 ms (15 leituras de `forge tps`). Sem comparacao com o desligado neste passo (e do passo 9).
- **Threads de fora nas guardas** (diagnostico de teste, em 13 boots com bots entrando e sendo teleportados): `Netty IO`
  (`callEvent`, `EventBus.post`, `sendPacket`), threads do plugin TAB (`sendPacket`), `User Authenticator` (`callEvent`)
  e um `pool-N-thread-M` (`EventBus.post`, algumas vezes com a fase rodando). **Nenhuma thread de E/S de chunks chegou a
  guarda nenhuma**, e nenhuma thread de fora chegou a guarda de escrita, de leitura, de carga de chunk ou de salvamento
  (fora o gancho de desligamento na parada forcada, que passou pelo portao aberto). Evento e pacote de thread de fora nao
  passam pelo portao (secao 8.2).
- **Classes finais** (dump do boot da fase vazia): `TesteBytecodeFinal` 37/37. Codigo de terceiros injetado ANTES da
  guarda, que por isso roda na thread de regiao antes de a operacao ser delegada (so no caminho de violacao): firewall
  `allowSetBlock` (`setBlock`); TickRelief `skipUnloadedNeighbour` e neostates `wakeHostedWater`
  (`notifyBlockOfNeighborChange`); hodgepodge `removeTEcache` (`setTileEntity`, `addTileEntity`: mexe em
  `cofh_recentTiles`); saverelief `beforeSave` (`saveAllChunks`). Depois do `return` novo: EtFuturum
  `notifyObserverOnSkippedNeighborUpdate` (`setBlockMetadataWithNotify`). Nenhuma classe da onda 1 chega nesses metodos
  (contadores em zero); precisam de veredito antes de liberar classe que chegue.
- **Jars (13 boots, 3 jars).** Com `fe8704f7...` (sete boots): fase vazia (os contadores, o custo, o JFR e o dump das
  classes finais sao deste jar), `escrever` + `carregar`, `erro`, `erro_serie`, `dormir` + `stop`, SIGTERM normal e a
  primeira rodada do SIGTERM com trabalhador preso. Com `a2961da8...` (a marca do vigia virou objeto de classe propria):
  a primeira rodada do vigia e a recusa. Com o jar final `78caab3c...` (quatro boots): as duas paradas forcadas, repetidas
  porque na primeira rodada a lista de regioes suspeitas nao saiu no console (o log4j ja tinha parado; agora as linhas da
  parada vao tambem direto para a saida do processo), e, por ultimo, `escrever` + `carregar` e `dormir` + `stop` de novo
  (o primeiro destes parte do mundo salvo pela parada do vigia: ele religa). **So no jar antigo:** fase vazia e custo,
  `erro`, `erro_serie`, SIGTERM normal; a recusa so no intermediario. Entre os tres jars so mudam classes de
  `hoshiestar/paralelo` (`FaseParalela*` e, no ultimo, `ParaleloJogo*`); as fontes do jogo e os patches sao os mesmos,
  e por isso o dump das classes finais nao foi refeito. O jar `fe8704f7` nao foi guardado: que ele ja tinha a marca fixa
  da fase vazia (commit `67a8cfc6`) vale pela ordem dos fatos (build as 22:13:20, commit as 22:14:11), nao por hash.
- **Casos de parada do teste 3 da secao 12 do plano:** `stop`, SIGTERM com a parada ligada, recusa com
  `parada.ligado: false`, SIGTERM com `dormir` maior que `espera_laco_segundos` e vigia do Spigot: todos rodados; em
  todos a JVM saiu, o mundo religou no boot seguinte e a conservacao fechou. O ultimo mundo da cadeia (do segundo
  `dormir` + `stop`) so foi contado, nao religado. Nao rodou: o terceiro caminho da regra 5 do plano
  (`G_SERVIDOR_NO_EXIT` da `MaquinaDeParada`), que nao foi provocado no modpack; e a parte de bordas do teste 3 (passo 7).
- **Prazo fixo do aborto:** os 10 s da secao 7 do plano (o plano deixava o valor para o passo 6) foram mantidos; as duas paradas
  forcadas esperaram os 10 s e salvaram em 15 a 16 s ao todo. O plano dizia que o limite duro da parada cresceria 10 s;
  a `MaquinaDeParada` nao foi mexida: a espera acontece dentro do salvamento da parada e conta em
  `parada.espera_salvar_segundos`, e o comando `hoshie paralelo estado` diz isso.

**Correcao da revisao do passo 6 (2026-11-29, carga sintetica: indicacao).** Copia nova de `prepare-test-env.sh`
(`degrauB/p6c/boot/copia`), 127.0.0.1, offline, mesma config e mesmos tres bots; jar da correcao `b300ec39...`; cada boot
parte do mundo salvo pelo anterior (o primeiro, do ultimo mundo da cadeia de cima, que assim tambem foi religado).

| Boot | O que | Resultado |
|---|---|---|
| `injetar escrever` + `carregar` | as duas operacoes delegadas, agora fora do monitor do gerenciador de plugins | 2 violacoes no log, as duas "rodou na thread 'Server thread' (isPrimaryThread() = true)"; crash-report da politica; parada limpa em 3,5 s |
| vigia do Spigot **com o script de reinicio existindo** (prazo de 20 s na copia, `dormir 150000`) | o caso do achado I1: antes, a thread do vigia ficava 122 s no portao (ate o tile acordar) | "Attempting to restart"; 10 s depois a regra de parada lista a regiao 2 (o tile da mesa, "rodando"); os tres jogadores sao expulsos no mesmo segundo, pela thread do vigia, com o portao aberto; o gancho reconhece o vigia, a segunda chamada da regra nao espera ("ja tinha sido chamada ha 10 s") e repete a lista; salvamento em 5,5 s; a JVM saiu com o tile ainda dormindo (viva aos 13 s, fora aos 41 s depois do vigia; pelo console, cerca de 17 s) |
| SIGTERM com a thread do servidor presa numa operacao delegada (`espera_laco_segundos: 5`, `injetar prender 150000`) | o caso do achado I2: antes, o `stopServer` travava em `disablePlugins()` (so nos testes isolados; nao havia como provocar no modpack) | o gancho desiste do laco em 5 s; a regra espera os 10 s e lista a regiao 2 ("pedindo") e "thread do servidor no meio de uma operacao delegada que nao voltou: carga de chunk ... em x=4650, z=4008"; o `disablePlugins()` volta (o console nao mostra as linhas dos plugins, porque o log4j ja tinha parado; o que se ve e a linha seguinte do `stopServer`) e o salvamento passa pelo portao aberto (15,6 s com os 10 s da regra); a JVM saiu 22 s depois do SIGTERM, com a operacao ainda presa |

Conservacao (itens das tres ilhas, por tipo): igual a base nos tres mundos salvos. Nenhum `kill` alem do `kill -TERM` do
terceiro boot. Threads de fora nas guardas, agora contando tambem `addEntity`, `removeEntity` e `addTileEntity` com a fase
fechada (m1): as mesmas de antes (`Netty IO`, TAB, `User Authenticator`, `pool-N-thread-M`, so em evento e pacote); **nenhuma
thread de E/S de chunks em guarda nenhuma** nos tres boots (do boot ate o ultimo `estado` antes da injecao: de 4 a 8 min cada, com os bots sendo teleportados).

### 10.11 Limites conhecidos e nao verificado

- **Duas threads de regiao rodando codigo de tile ao mesmo tempo nao foi mostrado no modpack.** No passo 6 so havia uma
  regiao elegivel; no passo 7 houve 4 lotes por tick e ate 3 threads de regiao na fase ao mesmo tempo, mas as amostras do
  JFR estavam na espera de teste, nao em `updateEntity` (secao 11). A concorrencia dentro de codigo de jogo so foi
  exercitada nos testes isolados.
- **A operacao delegada nao roda mais dentro do monitor do gerenciador de plugins** (revisao do passo 6, I2; desvio da
  frase "toda operacao delegada roda dentro desse monitor", que vinha da decisao 39f; o monitor continua declarado em todo
  `pedir` e `portao`). O que mudou de comportamento: uma thread de plugin que toma o monitor durante a operacao (um evento
  sincrono disparado de uma tarefa assincrona) e chega a uma guarda passa pelo portao e escreve junto com a thread do
  servidor, com os trabalhadores parados ate ela soltar o monitor. So no caminho de violacao. A ordem nova de travas
  (monitor, depois a trava da operacao) deixou de existir, e um evento assincrono disparado dentro da operacao volta a
  ser recusado com a mensagem de serie ("from primary server thread").
- **`callEvent` delegado preso num ouvinte:** a thread do servidor segura o monitor (o proprio `callEvent` o toma) e a
  parada vinda de outra thread espera em `disablePlugins()`, e o vigia do Spigot no evento de expulsao. Igual a serie
  (thread principal presa num ouvinte); nao foi mudado.
- **Menores da revisao do passo 6 que ficaram:** M2 (parada vinda de outra thread com a fase em MONTANDO: um lote que ja
  chegou sujo ainda roda em serie na juncao, como um tile em serie rodaria no original); M3 (pedido com posicao so suja o
  lote da regiao alvo; escrita aninhada da mesma operacao em outra regiao nao suja o lote dela); M4 (o efeito de um pedido
  sai antes dos adiados ja anotados no mesmo lote); M6 (caos e 10^6 ticks do passo 5 nao repetidos com as classes
  ligadas); codigo de terceiros injetado antes das guardas roda na thread de regiao no caminho de violacao (lista na
  secao 10.10); a juncao de uma fase abortada aplica adiados com o gancho ja salvando.
- **Fase abortada:** a juncao ainda aplica os adiados do que rodou, com o gancho de desligamento ja salvando em outra
  thread (a mesma corrida que existe hoje quando o gancho desiste de esperar o laco). Nenhum tile roda mais.
- **Erro com lotes publicados e sem a fase de volta** (secao 10.4): o ramo existe e para o servidor; nao ha teste que o
  alcance (so um erro dentro da `Barreira` o produz).
- **Classe do jogo carregada pela primeira vez numa thread de regiao** (o transformador roda nessa thread): nao visto;
  as classes das operacoes e dos adiados sao carregadas antes da primeira fase, na thread do servidor.
- **ChunkAPI no estagio 1 da carga assincrona** (`DataRegistryImpl.readChunkFromNBT`): nao lido ate o fim; no modpack
  nenhuma thread de E/S chegou a uma guarda.
- `hoshie paralelo modo` nao troca o modo em execucao. `rebaixar` continua sem registrar o conteudo do tile.
- O tamanho de pilha das threads de regiao e o padrao da JVM (o mesmo da thread do servidor).
- **Conferencia das fotos (secao 10.12):** cega 1 s depois de cada escrita de fora (m-A, agora visivel); escrita de fora
  parada mais de 1 s entre a guarda e a lista ainda da violacao falsa (m-B); a hora anotada pode andar para tras (m-D); o
  `sombra_ordenada` nao tem a dispensa (m-F). Se alguma thread de fora chega a uma guarda de escrita na producao: nao
  verificado.
- Diferencial desligado x paralelo e conservacao com a fase rodando: feitos no passo 7 (secao 11). Sem regressao contra o
  jar anterior, ganho com espera de teste e 24 h: feitos no passo 9; resultado em `docs/10-relatorio-degrau-b.md` (repositorio
  do projeto).

### 10.12 Conferencia das fotos: dispensa por hora (correcao do I1; decisao 48)

**O problema** (revisao final do passo 9, I1). A foto dos invariantes (tamanho e objeto das listas do mundo, antes e
depois da barreira) acusa como violacao toda diferenca sem pedido delegado. Mas o portao so segura a entrada de uma
thread de fora (secao 6.4): a thread solta pelo portao escreve depois da barreira, possivelmente depois da foto "antes"
da fase seguinte; a que passou pela guarda logo antes da fase pode estar no meio da escrita; e a guarda nao tem gancho de
saida. Uma escrita legal (plugin, rede) virava "invariante da fase quebrado" e parava o servidor.

**A correcao** (fork `8773874f`; `faeeae17` para a criacao da fase e a visibilidade). Portao e barreira nao mudaram.
- **Quem anota a hora:** toda thread que nao e a do servidor, nem de regiao, nem de E/S de chunks ("Chunk I/O Executor
  Thread"), ao passar por uma guarda de operacao que o portao seguraria (escrita, carga de chunk, salvamento, pontos
  adiados; nao leitura, sorteio no `world.rand`, evento do Forge nem pacote). Ela anota antes da escrita
  (`FaseParalela.escritaDeFora`): em `GanchosParalelo.checar` com a fase em qualquer estado, e nas guardas de
  `addEntity`, `removeEntity`, `addTileEntity` e em `GanchosAdiados.naoDescarregar` no ramo da fase FECHADA (que volta
  cedo); com a fase RODANDO, a guarda ativa anota de novo depois de sair do portao, antes da escrita
  (`FaseParalela.guarda`). A hora (`System.nanoTime()`) e uma so para todos os mundos: escrita de fora em
  outra dimensao tambem anota. Sem fase instalada (modos `sombra` e `sombra_ordenada`, ou antes da primeira fase) nada e
  anotado.
- **Quem le:** a thread do servidor, depois da foto "depois" (`FaseParalela.semConferencia`). A fase **nao compara** as
  fotos quando: (1) foi abortada ou a regra de parada ja foi chamada (o gancho de desligamento mexe nas listas enquanto
  salva; m1); (2) uma escrita de fora anotou a hora depois de 1 s antes da foto "antes" (`MARGEM_DE_FORA_NS`, fixo, sem
  chave); (3) a fase do servidor foi criada a menos de 1 s da foto "antes" (m-C: escrita de fora em curso antes de a fase
  existir nao deixou hora; a criacao conta como uma hora anotada, sem subir o contador de escritas de fora). Pedido
  delegado continua sendo violacao em qualquer caso: so a foto e dispensada. O `OrdenadaJogo` tambem nao conta invariante
  de fase abortada.
- **Contadores** (`hoshie paralelo estado`, modo `paralelo`, linha `fotos dos invariantes: fases sem conferencia N;
  diferencas descontadas N; escritas de fora (hora anotada) N`): *fases sem conferencia* = fases que nao compararam;
  *diferencas descontadas* = dessas, as que tinham diferenca nas fotos e nenhum pedido delegado (violacao falsa evitada ou
  violacao de verdade nao vista: o contador nao separa); *escritas de fora* = horas anotadas.
- **Aviso no log:** quando uma diferenca e descontada, a thread do servidor escreve uma linha WARN "[paralelo] fase N: as
  fotos dos invariantes mudaram sem pedido delegado, mas a fase nao as comparou (motivo); listas que mudaram: ...", com o
  total desde o boot. A primeira sai na hora; depois no maximo uma por 60 s, com quantas ficaram sem linha. Um erro ao
  escrever o aviso nunca vira violacao. Parada vinda de outra thread com o gancho mexendo nas listas deixa uma linha dessas
  com o motivo "parada do servidor" (esperado).

**O preco e o que sobra:**
- **m-A, cegueira de 1 s.** Qualquer guarda de escrita de thread de fora, mesmo de operacao que nao mexe nas listas da
  foto (aviso ao cliente, som, `markDirty`, carga de chunk ausente, em qualquer dimensao), desliga a conferencia da fase
  que comeca ate 1 s depois. Nesse tempo, um tile que mexa numa lista do mundo sem passar por guarda (o caso que so a foto
  pega) nao vira violacao; vira so diferenca descontada e aviso. Escritas de fora a cada menos de 1 s desligam a
  conferencia na pratica. Estreitar a dispensa (so operacoes que mudam o que a foto le, so o mundo da fase) nao foi feito.
- **m-B.** Escrita de fora que leva mais de 1 s entre a guarda e a lista (esperando o monitor do gerenciador de plugins
  num evento do Bukkit, pausa longa de GC, leitura de disco numa carga de chunk) e cai entre as duas fotos ainda da
  "invariante da fase quebrado": parada limpa, nada perdido. No teste de 24 h a propria leitura de heap da ferramenta
  (`GC.class_histogram`) provocou pausas de GC de ate 1,03 s, acima da margem de 1 s; como o contador de escritas de fora
  ficou em 0, nao havia escrita em transito e nao houve violacao falsa (deducao; relatorio, secao 4.2).
- **m-D.** Com duas threads de fora, a que leu o relogio primeiro pode gravar por ultimo e a hora anotada anda para tras;
  so vira violacao falsa se ela ficar parada mais de 1 s entre ler o relogio e gravar (mesma familia do m-B; nao
  reproduzido).
- As fases do primeiro segundo depois da criacao da fase do servidor nao comparam (custo do m-C).
- **m-F.** O modo `sombra_ordenada` tem a mesma foto sem dispensa: escrita de fora entre as duas fotos segue `ao_violar`.
- **Alcance:** nas copias de teste dos passos 6 a 7b as threads de fora so chegaram a guardas de evento e de pacote, que
  nao anotam (a conferencia fica ligada). Na producao: nao verificado.

**Nas 24 h (decisao 48):** diferencas descontadas maior que 0 = falha ate explicar (o driver `p8_24h.py` le a linha a
cada periodo e registra falha se ela nao vem no modo `paralelo` ou se `descontadas` nao e 0); escritas de fora crescendo
sem parar = a conferencia esta desligada na pratica, falha ate achar a thread (o driver so registra `sem_conferencia` e
`escritas_fora` por periodo; essa leitura e de quem analisa).

## 11. Onda 1 no modpack (passos 7 e 7b, 2026-11-29 e 30; carga sintetica: indicacao)

Jar `b300ec39...` (o da correcao do passo 6; nenhum codigo de producao mudou nos passos 7 e 7b). Copias de
`prepare-test-env.sh`, 127.0.0.1, offline, Java 21. Mundo com 8 sitios e 32 mini-bases (192 tiles da onda 1: bau, bau
duplo, bau-armadilha, bau de ender, mesa), um bot parado por sitio; no 7b, uma base do Mekanism na regiao protegida do
spawn como controle em serie. Ferramentas em `src/test/paralelo/ferramentas/` (`p7_*.py`, `p7b_*.py`, `p7lib.py`).

- **Regioes elegiveis:** 4 de 8 com tile; quase todo tick com lotes teve 4 lotes (media 3,99 em P1 a P4). Quais regioes ficam
  elegiveis depende da janela de chunks de cada bot: com a visao fixada em 4 no `spigot.yml` e no `server.properties` sao A,
  B, C e E (132 tiles); a regiao E e a juntada (sitios E1 e E2, 162 chunks). No passo 7 (sem a visao fixada) eram outras 4,
  com 120 tiles em lote. Derrubaram as demais: um `TileEntityRift` do DimDoors, o spawner da regiao do spawn, a regiao
  protegida do spawn e as masmorras fundas do AkashicBellow (D-79, D-81).
- **Teste 1 (diferencial):** congelados no mesmo tick, zero diferencas nas posicoes da montagem (bloco e NBT inteiro dos 192
  tiles; desses, os 120 que estavam em lote sao os que provam algo do modo `paralelo`) em D2, S, O e P1 a P4 contra D1; no
  mundo inteiro, P4 x D1 com baseline D2: so 4 diferencas fora do baseline, nenhuma em tile ou posicao de lote (cristais do
  ChromatiCraft perto do spawn e idade de item). No 7b, P3 x O com baseline D2: zero nos 192 tiles e nenhuma em regiao de lote.
- **Teste 2 (conservacao):** itens dos tiles iguais a base em todos os mundos salvos contados (27 no passo 7), inclusive
  depois das paradas forcadas; livro-caixa do Mekanism (controle em serie) igual em todas as 16 leituras do 7b, inclusive
  depois de `stop` e religar. Limite do plano: na onda 1 nenhum item se move dentro da fase.
- **Teste 3 (bordas e parada):** andarilhos entre os sitios, baus quebrados e repostos, `stop`, SIGTERM normal, SIGTERM com
  trabalhador preso, vigia com e sem script, recusa sem `parada`: JVM saiu, mundo religou, conservacao fechou. Bot abrindo bau,
  meio bau duplo, bau-armadilha e bau de ender: a regiao sai do lote enquanto o bau esta aberto e volta depois (~1 a 10 s);
  quebrar tira o tile. Corte de regiao em lote pelo orcamento: entra e sai certo. Jogador humano abrindo bau: nao testado.
- **Teste 4 (corrida e estresse):** 5 repeticoes com 1 a 4 threads: violacoes, pedidos delegados, portao, E/S de chunks numa
  guarda, falhas, invariantes e lotes sujos sem causa = 0. **Nenhuma violacao de tile da onda 1** em todo o passo (so as
  injetadas).
- **Teste 5 (mutacao):** os `injetar` detectados, com parada limpa ou rebaixamento; mundo religa.
- **Classes finais** (dump do jar `b300ec39`): `TesteBytecodeFinal` 37 ok em JDK 8 e 21; nos metodos alcancados pela onda 1,
  nenhum `monitorenter`, e o codigo de terceiros antes das guardas nao e alcancado com o bau fechado (D-80).
- **Custo:** fase com 4 lotes baratos 0,45 a 0,58 ms por tick (0,11 em `sombra_ordenada`); fase vazia 0,89% das amostras
  da thread do servidor no JFR de 5 min (a fase em si 0,14%). Com espera de teste de 20 ms nas 4 regioes e 3 threads, a
  fase foi a ~40 ms (4 lotes em 3 threads = 2 rodadas): indicacao do 7b, nao e o teste 7.
- **Pendentes:** testes 6 (sem regressao contra o jar anterior), 7 (ganho com espera de teste, custo da fase vazia e da
  sombra) e 8 (24 h), no passo 9.
