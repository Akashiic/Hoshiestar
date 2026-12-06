# Degrau C, passo 1: levantamento (sem código), cópia do repositório

Cópia de `/srv/hoshie/investiga/passo1-levantamento.md` sem os valores do item (i) e sem trecho de config. Dados brutos e `javap` longos: `/srv/hoshie/investiga/passo1/`.

Data: 2026-12-06. Investigador (Opus 5.5). Nenhum servidor ligado, nenhum commit, nenhum código de produção.
**Tema com risco de perder bloco** (gravação, leitura que falha, carga aninhada): conferi por bytes finais e fonte, não por resumo.

## Resumo (5 linhas)
1. Os bytes finais confirmam a forma livre de `CPS.loadChunk(II,Runnable)`, `CIP.callStage2`, `CW.loadChunk(IIZ)`, `RF.write`, `flush`, `CS.unloadWorld` e também de `ACL.loadChunk` (então a opção (a) do aninhado no caminho `safeLoadChunk` é possível).
2. Diferenças com o plano: `unloadQueuedChunks` tem um patch da DragonAPI (`STOPWORLDUNLOAD`); `Entity.readFromNBT` transforma qualquer `Error` em `ReportedException`, que `EntityList:175` engole (para entidade só a marca do "vai publicar" protege); a leitura também falha **calada** dentro do `RegionFile`, e isso não estava no E3.
3. (g) "Estava no disco" sai do cabeçalho do próprio `RegionFile` (em memória). (k) A versão anda pela identidade do objeto NBT, que o Hodgepodge já usa. (h) A corrida principal × File IO Thread **não acontece hoje** pelos caminhos do fork (o `CommandSaveAll` nem é registrado); o item 4 da §6.2 continua necessário por causa da tentativa final do próprio C. (e) Medição em volta da chamada `generate` do `GameRegistry.generateWorld`, com regras de nome.
4. Issue #15: o erro do tile é **apanhado** em 5 lugares (um por modo de execução), mas todos viram `Juncao.Falha` e são **decididos** num lugar só (`OrdenadaJogo.veredito` → `Juncao.decidir`).
5. Nenhuma diferença muda o desenho das §3.4/§6.2: 15 AJUSTES de texto, lista e teste. Uma pergunta volta ao admin: a issue #15 tem decisão única mas captura em 5 lugares. Travas: 9 jars.

Legenda: **[V]** verificado (arquivo:linha, `javap` ou comando citado); **[NV]** não verificado; **[D]** dedução a partir de [V].
Abreviações: CPS `ChunkProviderServer`, CIP `ChunkIOProvider`, CW `CraftWorld`, ACL `AnvilChunkLoader`, RF `RegionFile`,
CS `CraftServer`, VCHM `VanillaChunkHashMap`, AE `AsynchronousExecutor`. Linhas de fonte = `/srv/hoshie/work/Crucible/eclipse/cauldron/src/main/java/...`.
Dump = `/srv/hoshie/passo0/boot-controle/RFB_CLASS_DUMP/Launch/` (controle 1); controle 2 em `boot-controle2`.
Ferramenta que fiz para ver, por transformador, quais métodos mudaram: `meth.py` (apêndice do relatório fora do repositório).

---

## Evidência por item

### (a) Bytes finais dos métodos tocados — [V]
- 23 métodos/sobrecargas comparados pelo coletor A, todos com o **código** igual entre controle 1 e 2 (`/srv/hoshie/investiga/passo1/bytes/*.txt`, linha "veredito"). [V]
- O SHA da classe final muda entre os dois boots em 6 classes. Causa conferida: código igual e só a constant pool muda. Em ACL, o
  Mixin põe um UUID de sessão (`6a8e1d6c-…` × `d9517bb6-…`) e um prefixo aleatório no nome do lambda do Hodgepodge
  (`mdf89a22$hodgepodge_2$lambda$hodgepodge$queueDrain$0$0` × `mddeb8eb$…`). Comando: `diff` de `javap -c -p` sem `#n`, e
  `javap -v` com a pool ordenada. Nas outras 5 classes (CPS, RF, CW, CS, GameRegistry) o código é igual e só a pool difere. [V]
  **Consequência:** SHA de classe final não serve de trava, e teste nenhum pode casar por nome de método sintético do Mixin.
- O que cada transformador mudou em cada método (script `meth.py`): veja a tabela de injeções (item b). Resumo da forma:

| Método | Forma nos bytes finais | Fonte |
|---|---|---|
| `CPS.loadChunk(II,Runnable)`, `CPS.loadChunk(II)` `func_73158_c`, `CPS.provideChunk` `func_73154_d`, `CPS.safeLoadChunk` `func_73239_e` | só fork | 132 só muda `originalLoadChunk` e `populate` [V] |
| `CPS.originalLoadChunk` | DragonAPI `fire` (165, logo depois do `astore_3` em 163), observador (307), Hodgepodge `trackUnpopulated` (495), `aload_3; areturn` (513-514); exceção 152-168 → 171 `Throwable` (fork, CPS:248) | `javap -c -p -l` do final [V] |
| `CPS.unloadQueuedChunks` `func_73156_b` | **DragonAPI muda** (patcher `STOPWORLDUNLOAD`): depois do `ifne` de `DimensionManager.shouldLoadSpawn`, acrescenta `worldObj.playerEntities.isEmpty()` → `ifeq` para o fim | diff 045×065 [V]; log `boot-controle/console.log` "Successfully applied STOPWORLDUNLOAD" [V] |
| `CPS.populate` `func_73153_a` | DragonAPI troca `GameRegistry.generateWorld` por `WorldGenInterceptionRegistry.interceptChunkPopulation`; Hodgepodge `@WrapMethod countPopulationDepth` no método inteiro | diff 045×065 e 096×132 [V] |
| `CIP` (classe inteira), `ChunkIOExecutor`, `VCHM`, `AnvilSaveHandler` | só fork + renomeação | `meth.py`: só 001/045 [V] |
| `CW.loadChunk`/`chunkLoadPostProcess`/`regenerateChunk` | só fork (o mixin da Bellow só toca `getBlockAt`, `getBiome`, `setBiome`, `getTemperature`, `getHumidity`, `get/setEnvironment` e o construtor) | `meth.py` CW 132 [V] |
| `CS.unloadWorld` | só fork (132 muda `createBossBar`, 039 `resetRecipes`, S013 `getOfflinePlayers`) | [V] |
| `RF.write` `func_76706_a`/`func_76712_a`, `RF.getChunkDataInputStream` `func_76704_a` | só fork (132 muda `getChunkDataOutputStream` e, só por `ldc`→`ldc_w`, `getFilePathName`) | [V] |
| `ACL.loadChunk` `func_75815_a` | **só fork, sem tabela de exceções** | `catch.md`; `javap` final [V] |
| `ACL.saveChunk` `func_75816_a` | só fork; `catch Exception` 12-70 (ACL:223) | [V] |
| `ACL.loadChunk__Async`, `chunkExists`, `addChunkToPending`, `writeNextIO`, `writeChunkNBTTags`, `loadEntities`, `read/writeChunkToNBT` | Hodgepodge, ChunkAPI e Bellow (tabela b) | [V] |
| `GameRegistry.generateWorld` | CoFH `preGenerateWorld` (0) e `postGenerateWorld` (antes do `return`); DragonAPI `interceptIWG` em 292 | diffs 045×062×065 [V] |

### (b) Veredito por injeção — [V] salvo onde marcado
Ver a tabela "um veredito por injeção" mais abaixo. Dono do Mixin: `+unimixins-all-1.7.10-0.3.1.jar`
(`console.log`: "SpongePowered MIXIN Subsystem Version=0.8.7 Source=file:/srv/hoshie/base-68/mods/+unimixins-all-1.7.10-0.3.1.jar") [V].
Assim fica resolvida a dúvida do coletor A (a CustomNPC-Plus só traz uma cópia das classes).

### (c) Chamadores no modpack — [V] direto; transitivo [NV]
- `regenerateChunk`, `ChunkIOExecutor.syncChunkLoad`, `getSkipQueue`, `CW.loadChunk(IIZ)`: nenhum chamador nos 238 jars, jars aninhados incluídos (`chamadores.md` linhas 5-16) [V].
  **Logo, o ponto de troca depois de CPS:199 é o único caminho síncrono por `syncChunkLoad`** (nos mods; plugins [NV]).
- `originalLoadChunk`: 1 chamador, `Galacticraft BlockVec3.getTileEntityForce` (`chamadores.md:63`) [V]. É o caso da entrada "sem finally" da §3.4.
- `loadChunk`/`provideChunk` por nome SRG: 74 chamadas em 30 jars (`chamadores.md:20-97`) [V].
- Reflexão: `Akashic-DimDoors-Chunk-Gate-Fix` `ChunkGate.resolveLoadChunkMethod` (strings `func_73154_d`, `func_73158_c`, `loadChunk`, `provideChunk`, `chamadores.md:103-107`) [V];
  `DragonAPI ChunkInitProfilingHooks` é um transformador que procura `provideChunk`. **Não está aplicado** no boot de controle (`provideChunk` sem mudança de mod) [V]; a chave que o liga [NV].
  `sampler-1.60.1.jar` tem strings com esses nomes; para que servem [NV].
- **Etapa 1** (o que roda entre o "pedido" e o começo do corpo, na carga síncrona: `CIP.callStage1` → `ACL.loadChunk__Async` → `checkedReadChunkFromNBT__Async` → `readChunkFromNBT`):
  - Hodgepodge `loadInFlight`/`findUnwritten`: só mexe em mapas (`javap` de `MixinAnvilChunkLoader_LoadDuringSave`: `Map.get/put`, `List.iterator`, `monitorenter`) [V];
  - ChunkAPI `handler$zhf000$chunkapi$readChunkFromNBT`/`readSubChunks`/`readCustomData`: monta `Chunk` e `ExtendedBlockStorage`, sem chamada a mundo nem a provedor (`javap` do ACL final) [V]. Os gerentes de dados que outros mods registram no ChunkAPI [NV].
  - **Correção ao coletor B:** `ChunkGenScheduler.fillMissingNeighbors`/`forceProcessAged` e `MixinPlayerManager_ThrottleChunkGen.func_72685_d` **não são etapa 1**. Rodam no tick do `PlayerManager` e pedem chunk pela porta como qualquer pedido da principal [D a partir dos nomes dos métodos chamadores; o momento exato [NV]].
  - Veredito: nenhum pedido direto de chunk na etapa 1 [V]; pelos gerentes do ChunkAPI [NV].
- Mods que usam o ACL direto (varredura dos jars por `AnvilChunkLoader`, `javap` das classes achadas) [V]: `Akashic-PlayerChunkAsync` e `DragonAPI ReikaWorldHelper` chamam `ACL.chunkExists`
  (a resposta "existe" para entrada em "falhou", §6.2 item 5, vale para eles também); `llibrary WorldDataHandler` e `sampler.ab` leem o campo `chunkSaveLocation` (`field_75825_d`). Se eles leem arquivo de região por fora (R9) [NV].
  O `endlessids ChunkProviderSuperPatcher` cita o nome do ACL, mas não transforma o ACL no boot de controle (sem estágio dele no dump) [V].
- Quem chama `ACL.loadChunk` (`func_75815_a`): no fork, só `safeLoadChunk` (CPS:358) [V]; nos mods, nenhum chamador (a única ocorrência, `modularui DummySaveHandler`, é a declaração do método num carregador falso) [V].
  Mesmo assim, o gancho da opção (a) em `ACL.loadChunk` não faz nada quando não há entrada da porta para a coordenada [D].

### (d) Ouvintes — [V] direto; transitivo [NV]
- 31 métodos com `ChunkDataEvent$Load`/`$Save` (15 Load, 16 Save) em 17 jars. Nenhum chama `getBlock`, `getChunkFromChunkCoords`, `provideChunk` ou `loadChunk` no próprio corpo (`ouvintes.md`) [V].
- **NeoStates** `WaterRelight.onChunkLoad`/`WaterTicks.onChunkLoad` ouvem `ChunkEvent.Load`, e esse evento sai de `Chunk.onChunkLoad` (`Chunk.java:1051`).
  `onChunkLoad` roda **depois** da publicação nos dois caminhos: CPS:262 `add` → CPS:269 `onChunkLoad`; CIP:46 `add` → CIP:48 `onChunkLoad` [V].
  E `WaterRelight.onChunkLoad` só põe na fila; `loaded(World,int,int)` confere `chunkExists` antes de `getChunkFromChunkCoords` (`javap`) [V].
  **Logo, não é gatilho do R6** (aninhado na mesma coordenada) [V].
- **Bellow** `DeepTiles.restore` (roda dentro de `loadEntities`, antes da publicação): só chama NBT, `BellowAPI.getMinY(World)` e `DeepDataManager.isNewer(Chunk)` (`javap`, um nível) [V]; o que esses dois chamam [NV].
- ExtraUtilities `WorldGenEnderLillies.loadData/saveData` (sem `@SubscribeEvent` visível) [NV].

### (e) Onde medir por `IWorldGenerator` sem quebrar a DragonAPI — [V]
- Cadeia nos bytes finais: `CPS.populate` → `WorldGenInterceptionRegistry.interceptChunkPopulation` (posta `ChunkPopulationEvent` no `EVENT_BUS`; se o evento for cancelado, **não** chama `generateWorld`) → `GameRegistry.generateWorld` → `interceptIWG` (`IWGWatcher.canIWGRun` pode pular o gerador) → `IWorldGenerator.generate` (`javap` de `WorldGenInterceptionRegistry`) [V].
- Âncoras dos patchers (`javap` das classes `Patchers` da DragonAPI) [V]:
  - `IWGInterception`: **primeira** chamada de nome `generate` em `generateWorld` (`ReikaASMHelper.getNthMethodCallByName` compara com `String.equals`); se não acha, lança `NoSuchASMMethodInstructionException`;
  - `ChunkPopulationEvent`: primeiro `invokestatic` em `populate` com dono que contém `GameRegistry` e nome igual a `generateWorld`;
  - CoFH (`cofh.asm.ASMCore`): põe `preGenerateWorld` no começo e `postGenerateWorld` antes do `RETURN` (opcode 177).
- **Ponto recomendado:** patch no fork em `GameRegistry.generateWorld` (fonte em `eclipse/cauldron/.../GameRegistry.java`), com uma chamada `void` antes
  de `generator.generate(...)` (linha 137, offset 282) que recebe o gerador e outra logo depois (antes do `goto` do laço, linha 139, offset 295).
  Regras: o nome das nossas chamadas nunca é `generate`; nenhum `return` novo; nenhum `try/finally` novo. Exceção do gerador deixa a medição aberta,
  fechada no próximo "antes" ou no "pronto" da porta [D].
  A DragonAPI já tem medição por gerador (`WorldgenProfiler`, em `interceptIWG` offsets 57-155), atrás de uma chave dela; não usar [V a existência].
- Não medir dentro de `CPS.populate`: ali casam a DragonAPI (`invokestatic generateWorld`) e o `@WrapMethod` do Hodgepodge [V].
- Achado ao lado: o `@WrapWithCondition` da Galacticraft (`ChunkProviderServerMixin`, alvo `GameRegistry.generateWorld` em `populate`) **não se aplica**, porque a DragonAPI (065) trocou a chamada antes do Mixin (132).
  O método `checkOtherModPreventGenerate` foi unido à classe e ninguém o chama (`grep` no `javap` final) [V]. É exemplo do R14 em que um mod "desliga calado". Isso já acontece hoje, sem o C.

### (f) Exceção na população (E2) — [V] nas camadas listadas
- Sem tabela de exceções: `interceptIWG`, `interceptChunkPopulation`, `DynamicRetrogenSettings$Generator.generate`, `ReikaMystcraftHelper$IWGRelay.populate`, `GameRegistry.generateWorld`, CoFH `WorldHandler` (`populacao-catch.md`; conferi `interceptChunkPopulation` e `interceptIWG` no `javap`) [V].
- Na subida: `EventBus.post` apanha `Throwable`, chama o handler e relança (`Throwables.propagate`, EventBus.java:169-173 e 187-190; bytes 108-137 e 185-207) [V]; `CPS.populate` usa try-with-resources (`Throwable` → `addSuppressed` → relança) [V]; o `countPopulationDepth` do Hodgepodge só tem `finally` (`any`) [V].
- Veredito: nessas camadas a exceção da população sobe até quem pediu. Gerador de terceiro que engole no próprio `generate` [NV].

### (g) Como saber "o chunk estava no disco" para a quarentena (E3) — [V] código; desenho [D]
- Fato novo [V]: `RF.getChunkDataInputStream` (RF:113-163) devolve `null` **calado** com o cabeçalho dizendo que o chunk existe: setor além do fim do arquivo (RF:132-133),
  tamanho inválido (RF:138-141), compressão desconhecida (RF:155) e `IOException` (RF:160-162, só `printStackTrace`).
  Hoje isso parece "chunk não existe": `loadChunk__Async` devolve `null` (ACL:128-131), a CIP passa `null` (CIP:27-32), o ramo `null` chama `originalLoadChunk` (CIP:37-40),
  que lê de novo, recebe `null` e **gera por cima**. Esse gatilho **não está** na tabela E3 do plano.
- Sinal "estava no disco": o **cabeçalho do próprio `RegionFile`** (`chunkExists(x,z)` → `isChunkSaved`, deslocamento ≠ 0: RF:109-110 e RF:287-288, vetor `offsets` em memória, lido na abertura RF:77).
  Não lê byte de chunk, não passa por fora do Hodgepodge (o Hodgepodge só guarda cópias **mais novas**, pendente e em voo) e usa o mesmo objeto do `RegionFileCache` [V].
- Onde ligar a marca "leitura falhou" (todos em código só do fork) [V a forma, D o desenho]:
  1. dentro de `RF.getChunkDataInputStream` (forma livre), nos `return null` com deslocamento ≠ 0, sob o monitor do arquivo (atômico em relação à gravação);
  2. no `catch (IOException)` de `CIP.callStage1` (CIP:23; classe de forma livre), para NBT corrompido;
  3. nos `return null` de `checkedReadChunkFromNBT__Async` (ACL:154-162; o Mixin só trocou `ldc` por `ldc_w`), para "sem Level/Sections";
  4. no `catch (Exception)` de `safeLoadChunk` (CPS:375; método só do fork) e, para o caminho assíncrono, no "vai publicar" que não chega (E3b).
  Em todos: marca só se o cabeçalho diz ≠ 0 **e** a cópia não veio da lista pendente nem da em voo (essas são mais novas e ainda vão ao disco).
- A cópia dos bytes velhos para a quarentena roda dentro de `RF.write` (forma livre, `synchronized`, RF:186), antes de sobrescrever, lendo os setores do próprio arquivo.
  É o arquivo copiando a si mesmo, não uma carga de chunk [D].
- Janela [D, NV no teste]: entre o `null` e a consulta ao cabeçalho, uma gravação nova de X não pode começar, porque X não está carregado e pendente/em voo já foram olhados. Só a tentativa final da §6.2 pode gravar X nesse meio. Por isso a opção 1 (dentro do monitor) é a recomendada.

### (h) A corrida principal × File IO Thread na mesma coordenada acontece? — **Não, pelos caminhos do fork** [V]; plugins [NV]
- O único caminho do fork em que a principal grava chunk é `WorldServer.saveChunkData` (:1141) → `CPS.saveExtraData` (:503-507) → `ACL.saveExtraData` (:297, laço de `writeNextIO`).
  O único chamador de `saveChunkData` é `CommandSaveAll.java:64` (`/save-all flush`) [V, `grep` no fork].
- **Mas o `CommandSaveAll` não é registrado** no servidor dedicado: o `registerCommand(new CommandSaveAll())` está dentro de um comentário (`ServerCommandManager.java:88-94`) [V].
  Ele também não aparece no dump do boot (`find … -iname "*CommandSave*"` só acha uma classe da Forestry) [V]. O `save-all` do console vai para o `SaveCommand` do Bukkit
  (registrado em `SimpleCommandMap.java:32`), que chama `CraftWorld.save()` → `saveAllChunks(true, null)` (`src/main/java/org/bukkit/craftbukkit/v1_7_R4/CraftWorld.java:844-856`) [V].
  `saveChunks(true)` não drena (CPS:469-502, sem `saveExtraData`) [V]. A lista de comandos vanilla do Bukkit (`CraftServer.setVanillaCommands`, CraftServer.java:360+) não inclui `CommandSaveAll` (`grep`) [V].
  A chave `replace-commands` do Spigot pode mudar quem atende o comando; é config e não abri [NV].
- Na parada também não há dois gravadores: `saveAllChunks(true)` não drena, e o `flush` só espera a File IO Thread (`AnvilSaveHandler.java:55`) [V].
- Nos mods: nenhum chamador de `func_104140_m` (`saveChunkData`, SRG conferido em `mcp2srg.srg`) e nenhum de `writeNextIO` sobre ACL (as ocorrências de `func_75814_c` são do Hodgepodge: o lambda do `SaveQueue`, que roda na própria File IO Thread, e o `WorldDataSaver`, que grava dados de mundo e não chunks) [V].
  As 23 classes com `func_104112_b` são provedores que implementam o método; se alguma o **chama** [NV]. Nos plugins [NV]. O código `hoshiestar.*` não chama nenhum desses (`grep`) [V].
- Como a corrida seria, se houvesse um segundo gravador [D]: v1 de X sai da lista na File IO Thread (ACL:265) e grava fora da trava; v2 de X entra e é tirada por outra thread.
  `RF.write` é `synchronized` por arquivo (RF:186), mas a ordem de entrada no monitor é livre, então v1 pode ficar por cima de v2. O mapa em voo do Hodgepodge guarda **um** NBT por coordenada e não separa os gravadores
  (`markInFlight` sobrescreve; `clearInFlight` só tira se for o mesmo objeto, `if_acmpne`) [V].
- Veredito: hoje só há um gravador de chunk (a File IO Thread). **O segundo gravador nasce com o próprio C**: a tentativa final da §6.2 item 8 roda na principal.
  Por isso o item 4 da §6.2 continua necessário, e o caso "dois gravadores" do passo 8 fica, com um segundo caso para um plugin que chame `saveChunkData`.

### (i) Chaves só ligado/desligado
Os valores ficam **só** no relatório fora do repositório (`/srv/hoshie/investiga/passo1-levantamento.md`, item (i)); nenhum valor nem trecho de config vem para cá.
Fatos que não dependem dos valores:
- Os mixins do Hodgepodge ligados a `fixChunkLoadDuringSave` (`loadInFlight`, `existsInFlight`, `markInFlight`, `clearInFlight`), `fixChunkSaveQueueRace` (`queueDrain`) e `throttleChunkGeneration` (`countPopulationDepth`, `trackUnpopulated`) **estão aplicados nos bytes finais** do boot de controle [V]. O plano já parte disso.
- `enableOversizedChunk` e `loadChunkOnRequest` **não são chaves do Hodgepodge**: são do Crucible (`CrucibleConfigs.java:137` e `:19`, padrão `true`, lidas em RF:19 e CPS:80) [V].
  O valor efetivo na cópia [NV, ver o relatório fora do repositório]. Implicação: o plano não deve depender desse valor. O sinal de falha do `return` calado (RF:204) fica nos dois casos.

### (j) Forma de `ACL.loadChunk` e todo `catch` que engole — [V] nas classes do jogo; código de mod [NV]
- `ACL.loadChunk` (`func_75815_a`): sem tabela de exceções, só código do fork. `chunk` está numa variável antes de `loadEntities` (ACL:91-93). **Serve de gancho `void` para a opção (a)** [V].
- **Entre o pedido aninhado (etapa 2) e o "vai publicar":**

| # | Lugar | Tipo | O que faz | Fonte |
|---|---|---|---|---|
| 1 | `Entity.readFromNBT` `func_70020_e`, Entity.java:1660 | `Throwable` | em volta de `IExtendedEntityProperties.loadNBTData`: registra e **engole** | bytes 359-381→384 [V] |
| 2 | `Entity.readFromNBT`, Entity.java:1749-1754 | `Throwable` | crash report e relança como `ReportedException` (**vira `RuntimeException`**, mesmo se era `Error`) | bytes 6-758→761 [V] |
| 3 | `EntityList.createEntityFromNBT` `func_75615_a`, EntityList.java:164 e :175 | `Exception` | registra; entidade = `null` (**engole**, inclusive o item 2) | `catch.md`; fonte [V] |
| 4 | `TileEntity.createAndLoadEntity` `func_145827_c`, TileEntity.java:119 e :134 | `Exception` | registra; tile = `null` (**engole** `Exception`; `Error` passa) | [V] |
| 5 | `EventBus.post` (ouvintes de `ChunkDataEvent.Load`, CIP:44 e ACL:94), EventBus.java:169-173 e 187-190 | `Throwable` | handler e **relança** | bytes [V] |
| 6 | `ACL.loadEntities`, `ACL.loadChunk`, `CIP.callStage2` | — | nenhum `catch` | `javap` [V] |
| 7 | `AE.Task.finish` (AE:169-201) | `any` | só `finally` | bytes 87-239 [V] |
| 8 | `CPS.safeLoadChunk` `func_73239_e`, CPS:375 | `Exception` | **engole** `Exception`, devolve `null` e o chunk vai para a geração (`Error` passa) | [V] |
| 9 | `CPS.originalLoadChunk`, CPS:248-256 | `Throwable` | só na faixa 152-168 (o `provideChunk` do gerador, CPS:246): crash report e relança | [V] |
| 10 | `SimplePluginManager.fireEvent`, :523 | `Throwable` | **engole**; mas os eventos do Bukkit no caminho (`ChunkLoadEvent`, CIP:58 e CPS:281) saem **depois** da publicação | [V] |
| 11 | código de mod dentro de `readFromNBT`, `readEntityFromNBT`, ouvintes e o mixin `praesidium_evolutionis readInject` em `TileEntity.readFromNBT` | ? | [NV] (o `readFromNBT` final do tile não tem tabela de exceções [V]) | — |

- **Entre a porta e o chamador:** `CPS.provideChunk` tem `catch Throwable` (bytes 131-139), mas só em volta de `isProfilingWorld` (CPS:325-332); não cobre a carga [V].
  `CPS.populate`: try-with-resources, relança [V]. Pedido delegado do Degrau B: `Barreira.java:528` guarda e `:782` relança **o mesmo objeto** na thread de região [V].
  Chamadores acima (tick do mundo, mods): [NV] (o laço do servidor faz crash report).
- Consequência para a §3.4: na entidade, um `Error` lançado dentro de `readFromNBT`/`readEntityFromNBT` vira `ReportedException` (item 2) e `EntityList:175` o engole (item 3).
  Em `loadNBTData` é engolido direto (item 1). **Só a marca conferida no "vai publicar" protege**. O desenho já tem a marca; o texto e o teste do passo 7 precisam dizer isso.
  No tile, o `Error` passa pelo item 4. No caminho `safeLoadChunk`, um `Error` não é apanhado em CPS:375 nem em `originalLoadChunk` (a chamada CPS:233 fica fora da faixa 152-168) e derruba o servidor pelo chamador [D a partir de V].

### (k) A versão da gravação anda junto do NBT sem mudar o `PendingChunk`? — Sim [V no código; desenho D]
- O `NBTTagCompound` nasce novo em cada `saveChunk` (ACL:216). O **mesmo objeto** vai para o `PendingChunk` (ACL:241 ou :247), sai em `writeNextIO` (ACL:265) e é gravado por `writeChunkNBTTags(p.nbtTags)` (ACL:287) [V].
- O Hodgepodge já usa essa identidade: `clearInFlight` só tira a entrada se `inFlight.get(coord) == pending.getNbtTags()` (`if_acmpne`) [V]. O `batchedNBTWrite` (FastChunkWrite) é síncrono: serializa num `ByteArrayOutputStream` e escreve na mesma thread [V].
- `RF.write` roda dentro do `close` do fluxo (ACL:288 → `RegionFile.ChunkBuffer.close` → `RF.write`). Entre as classes carregadas no boot, só `RegionFile` e `RegionFile.ChunkBuffer` citam `func_76706_a`/`func_76712_a`;
  nos jars de mods, só o `MixinRegionFile` do Hodgepodge, que **não está aplicado** (`grep` no dump e varredura dos jars) [V].
- Desenho [D]: um mapa por identidade (NBT → versão) sob `syncLockObject` e um valor por thread posto em `writeNextIO` logo antes de `writeChunkNBTTags`, lido em `RF.write` e limpo depois do `try/catch`. Nenhum campo novo no `PendingChunk`.
- Cuidados de forma [V]: em `writeNextIO` não pôr chamada nova a `List.remove(int)` (o `@Redirect markInFlight` casa essa chamada) nem `return` novo (`@Inject RETURN clearInFlight`).
  Em `addChunkToPending`, nenhuma chamada nova a `ThreadedFileIOBase.queueIO` (redirect `queueDrain`). Em `chunkExists`, o `ChunkCoordIntPair` vem de `chunkExistsReusable`, um objeto **reaproveitado** do Hodgepodge: não guardar a referência.
- Risco ao lado [V]: o Hodgepodge tem `MixinRegionFile` (`SPIGOT_EXTENDED_CHUNKS`), com `@Overwrite` de `RF.write` e `chunkExists` e `@ModifyArg` em `getChunkDataInputStream`.
  Ele é excluído quando o Bukkit está presente (`Mixins.class`: `addExcludedMod(TargetedMod.BUKKIT)`, offsets 9481-9484) e não aparece nos bytes finais. Se um dia se aplicasse, apagaria os ganchos da §6.2 sem aviso. O teste `javap` deve conferir.

### (l) Threads do agendador do Bukkit são `ThreadPoolExecutor`? — [V]
- Bytes finais de `CraftScheduler`: `Executors.newCachedThreadPool(ThreadFactoryBuilder…"Craft Scheduler Thread - %1$d"…)` no campo `executor` (offsets 60-78) [V].
  `newCachedThreadPool(ThreadFactory)` devolve um `ThreadPoolExecutor` (javadoc do JDK) [V na documentação; não conferi a classe em tempo de execução].
- A fila de chunk é outro `ThreadPoolExecutor` (`AsynchronousExecutor.java:39`, `agendador.md`) [V].

---

## Tabela: um veredito por injeção (classes que a porta toca)
Jar e SHA-256 conferidos com `sha256sum` em `/srv/hoshie/base-68/mods` [V]. "Conflita?" = conflita com o gancho que o plano põe ali.

| Classe | Método | Transformador (NNN) | Jar | SHA-256 | O que faz | Conflita? |
|---|---|---|---|---|---|---|
| CPS | todos | 001 PatchingTransformer | o próprio server.jar | — | código do fork (inclui os ganchos do B) | é onde a porta entra |
| CPS | `originalLoadChunk` | 065 DragonAPI `CHUNKGENERATIONEVENT` | DragonAPI 1.7.10 V33b-ForbiddenFix1.jar | 409ea21b07159ea52bf90e3a5c508a43a22159e3434ced79a14276d313d581ca | `aload_3; invokestatic ChunkGenerationEvent.fire` perto do último `astore_3` | não, se a porta não puser `astore_3` novo (R14) |
| CPS | `originalLoadChunk` | 096 Akashic ChunkGen Repair | Akashic-DragonAPI-ChunkGeneration-Runtime-Fix-1.0.0-serveronly.jar | 635ad4cbcb1979e03fda1ab3f90e6651b3d90b7369b7be744b410ce4d3578a6d | põe `astore_3` antes do `fire` (exige um só `fire`) | não, mesma regra |
| CPS | `originalLoadChunk` | 132 Mixin (Hodgepodge `trackUnpopulated`, `@WrapOperation` em `Chunk.populateChunk`) | hodgepodge-2.8.10.jar | 902b3b9d19e41314210d34fe21b79069f152503bf5dbc6e7dc3a780416d48a3f | envolve `populateChunk` (usa locais 10-14) | não: o "pronto" fica depois de CPS:299 e antes de `aload_3; areturn` |
| CPS | `populate` | 065 DragonAPI `CHUNKPOPULATIONEVENT` | DragonAPI | 409ea21b… | `generateWorld` → `interceptChunkPopulation` | não há gancho do C aqui |
| CPS | `populate` | 132 Hodgepodge `countPopulationDepth` (`@WrapMethod`) | hodgepodge | 902b3b9d… | envolve o método inteiro | idem |
| CPS | `populate` | 132 Galacticraft `@WrapWithCondition` | Galacticraft-4.0-Akashic.jar | 1e5133f003ed0bffe641c5be3f1ea9e5722f41e403c89f83186e0e3d7301744c | **não aplicado** (alvo já trocado pela DragonAPI) | não; registrar como "já calado hoje" |
| CPS | `unloadQueuedChunks` | 065 DragonAPI `STOPWORLDUNLOAD` | DragonAPI | 409ea21b… | só descarrega a dimensão se não houver jogador | **plano diz "só Guava e Forge"**: ajustar o texto; o gancho "fora" não conflita se não houver chamada nova a `shouldLoadSpawn` antes da original |
| CPS | `<clinit>` | 075 FoamFix | FoamFix-1.7.10-universal-1.0.4.jar | 3c82a60149f024d9a02cd582ffd49aee36dba2394af3065e054d8e6b5364d3c6 | só inicializador estático | não |
| CPS | renomeação | 045 Deobf (CoreTweaksProxy) | núcleo (lançador) | — | nomes SRG | não |
| CIP | — | só 001/045 | — | — | forma livre | não |
| CW | `getBlockAt`, `getBiome`, `setBiome`, `getTemperature`, `getHumidity`, `get/setEnvironment`, construtor | 132 Bellow `keepNegativeY` (`@Constant`) | AkashicBellow-0.1.0-beta.7.jar | f78dcdfd6d0eb7ce476ebcad5613c56de927baf49955abacc697137a510c62c3 | Y negativo | não (métodos de carga intocados) |
| ACL | `loadChunk__Async` | 132 Hodgepodge `loadInFlight` (`@Inject HEAD`, cancelável) | hodgepodge | 902b3b9d… | devolve a cópia em voo | não: "falhou" é consultado no corpo original, depois |
| ACL | `chunkExists` | 132 Hodgepodge `existsInFlight` (HEAD) + `chunkExistsReusable` (`@Redirect new CCIP`) | hodgepodge | 902b3b9d… | em voo = existe; CCIP reaproveitado | não, se a porta não guardar o CCIP |
| ACL | `addChunkToPending` | 132 Hodgepodge `queueDrain` (`@Redirect queueIO`) | hodgepodge | 902b3b9d… | uma inscrição na fila de E/S | não, se não houver `queueIO` novo |
| ACL | `writeNextIO` | 132 Hodgepodge `markInFlight` (`@Redirect List.remove`) + `clearInFlight` (`@Inject RETURN`) | hodgepodge | 902b3b9d… | cópia em voo | não, se não houver `List.remove` nem `return` novos |
| ACL | `writeChunkNBTTags` | 132 Hodgepodge `batchedNBTWrite` | hodgepodge | 902b3b9d… | escrita síncrona num buffer | não (o C não mexe aqui) |
| ACL | `readChunkFromNBT`/`writeChunkToNBT` | 132 ChunkAPI (handlers HEAD que cancelam) | chunkapi-mc1.7.10-0.8.4.jar | 054e695ca938f20930fa59a97441df4a192ee10cd2cda77487c51a98ce06f00e | substitui a (de)serialização | não: nada do C dentro (R13) |
| ACL | `loadEntities` | 132 Bellow `restoreDeepTiles` (`@ModifyVariable`) | AkashicBellow | f78dcdfd… | repõe tiles profundos | não |
| ACL | construtor, `<clinit>` | 132 Hodgepodge (campos) / 075 FoamFix | hodgepodge / FoamFix | — | campos novos | não |
| ACL.PendingChunk | — | 132 Hodgepodge (acessores) | hodgepodge | 902b3b9d… | `hodgepodge$getChunkCoordinate`/`getNbtTags` | não (o C não muda a classe) |
| RF | `getChunkDataOutputStream` | 132 Hodgepodge `pooledDeflater` | hodgepodge | 902b3b9d… | deflater reaproveitado | não |
| RF | `write`, `getChunkDataInputStream` | — | — | — | forma livre (`MixinRegionFile` excluído com Bukkit) | não |
| AnvilSaveHandler | — | só 001/045 | — | — | forma livre | não |
| CS | `resetRecipes` | 039 Hodgepodge `ThermosFurnaceSledgeHammer` | hodgepodge | 902b3b9d… | receitas | não |
| CS | `createBossBar` | 132 Mixin (NecroTempus/boss bar) | dono [NV] | — | troca a exceção pela boss bar | não |
| CS | `getOfflinePlayers` | S013 `rfb-modern-java.uuid` | lançador RFB [NV] | — | UUID | não |
| VCHM | — | só 045 | — | — | forma livre | não |
| GameRegistry | `generateWorld` | 062 CoFH | CoFHCore-[1.7.10]3.1.4-329.jar | acefa71392eff745dcfd6d6d5e49b6586e2e4e103d1260f4674f622152ef6f60 | `pre`/`postGenerateWorld` (antes do `RETURN`) | não, se não houver `return` novo |
| GameRegistry | `generateWorld` | 065 DragonAPI `IWGINTERCEPTION` | DragonAPI | 409ea21b… | 1ª chamada `generate` → `interceptIWG` | não, se nosso nome não for `generate` |
| GameRegistry | `registerItem`/`registerBlock` | 132 Hodgepodge (stats) | hodgepodge | 902b3b9d… | estatísticas | não |
| (todas as 132) | — | motor Mixin | +unimixins-all-1.7.10-0.3.1.jar | ad0ea4f92daf7bf7ec5c10e16258425e47929126954aea5d80df69ce26cd7318 | aplica todos os mixins | — |

## Tabela: um veredito por ouvinte (etapa 2 e logo depois)
| Ouvinte | Evento / ponto | Momento | Lê mundo? | Gatilho R6? |
|---|---|---|---|---|
| 29 métodos `@SubscribeEvent` de `ChunkDataEvent.Load/Save` (AM2, ATM, Bellow, BigReactors, CoFH, CCC, Forestry, GC, Mekanism, Mirai, MrTJP, NeoStates `WaterSave`, Thaumcraft, ExtraUtils `SpecialEventCoordinator`, ImmersivePetroleum) | Load: CIP:44 / ACL:94 (antes da publicação) | etapa 2 | não, no próprio corpo [V] | não direto [V]; transitivo [NV] |
| ExtraUtils `WorldGenEnderLillies.loadData/saveData` | registro manual | [NV] | não, no corpo [V] | [NV] |
| Bellow `MixinAnvilChunkLoader_DeepTiles` → `DeepTiles.restore` | `loadEntities` | etapa 2 | não (NBT, `getMinY`, `isNewer`) [V] | não [V, um nível] |
| NeoStates `WaterRelight.onChunkLoad`, `WaterTicks.onChunkLoad` | `ChunkEvent.Load` em `Chunk.onChunkLoad` | **depois** da publicação (CPS:269, CIP:48) | sim, vizinhos já carregados (`chunkExists` antes) [V] | **não** [V] |
| Ouvintes Bukkit de `ChunkLoadEvent` | CIP:58, CPS:281 | depois da publicação | — | não (X já está no mapa) [V] |

## Lista FECHADA de travas SHA-256 (passos 5 a 9)
Conferir no boot. Se não bater, o recurso que depende do jar desliga com aviso alto. Valores de `sha256sum` [V].

| Jar (em `mods/`) | SHA-256 | Por quê | Passos |
|---|---|---|---|
| `DragonAPI 1.7.10 V33b-ForbiddenFix1.jar` | 409ea21b07159ea52bf90e3a5c508a43a22159e3434ced79a14276d313d581ca | `fire` em `originalLoadChunk`, `interceptChunkPopulation`, `STOPWORLDUNLOAD`, `interceptIWG` | 5, 7, 10 |
| `Akashic-DragonAPI-ChunkGeneration-Runtime-Fix-1.0.0-serveronly.jar` | 635ad4cbcb1979e03fda1ab3f90e6651b3d90b7369b7be744b410ce4d3578a6d | exige um só `fire` depois do `astore_3` | 5, 7 |
| `hodgepodge-2.8.10.jar` | 902b3b9d19e41314210d34fe21b79069f152503bf5dbc6e7dc3a780416d48a3f | em voo, fila, `writeNextIO`, `chunkExists`, `trackUnpopulated`; `MixinRegionFile` excluído | 5, 8, 9 |
| `chunkapi-mc1.7.10-0.8.4.jar` | 054e695ca938f20930fa59a97441df4a192ee10cd2cda77487c51a98ce06f00e | cancela `read/writeChunkToNBT` (R13) | 5, 8, 9 |
| `AkashicBellow-0.1.0-beta.7.jar` | f78dcdfd6d0eb7ce476ebcad5613c56de927baf49955abacc697137a510c62c3 | `loadEntities` (etapa 2) | 5, 7 |
| `CoFHCore-[1.7.10]3.1.4-329.jar` | acefa71392eff745dcfd6d6d5e49b6586e2e4e103d1260f4674f622152ef6f60 | `pre`/`postGenerateWorld` | 10 |
| `Akashic-DimDoors-Chunk-Gate-Fix-1.0.3.jar` | ef8477dbd3de6602fad3b2836bbbcb9b7c8661337c7f0bd4cd3d1ffc616f1bc2 | reflexão por nome em `loadChunk`/`provideChunk` (R15) | 5 |
| `Galacticraft-4.0-Akashic.jar` | 1e5133f003ed0bffe641c5be3f1ea9e5722f41e403c89f83186e0e3d7301744c | chama `originalLoadChunk` direto (entrada "sem finally") | 5, 7 |
| `+unimixins-all-1.7.10-0.3.1.jar` | ad0ea4f92daf7bf7ec5c10e16258425e47929126954aea5d80df69ce26cd7318 | motor Mixin 0.8.7 que aplica tudo acima | 5 a 9 |

Fora da lista, com motivo: FoamFix (só `<clinit>`), NeoStates (ouvinte depois da publicação), CustomNPC-Plus (o Mixin carregado é o da UniMixins), `Akashic-Crucible-ChunkAPI-Bridge-1.1.0-serveronly.jar` (o único mixin, `S26BulkChunkApiBridgeMixin`, mexe no pacote de chunks em lote; nenhuma referência ao ACL; `unzip -l` e `mixins.akashic_chunkapi_bridge.json` [V]) e jars de `plugins/` (não abertos) [NV].
Jar do servidor: controle `4b3a8983…a833229`, produção `7b531764…479ed91`. CRC: das 5420 entradas, só `binpatches.pack.lzma` difere (`/srv/hoshie/passo0/crc-original-x-controle.txt`) [V].

## Issue #15 (decisão 59c): onde o erro do tick de uma região é apanhado
Caminho: `/home/user/Hoshiestar/servidor/src/main/java/hoshiestar/paralelo/` (`grep -n "catch *("` em todos os arquivos, e leitura de cada trecho citado abaixo) [V].
- **Captura** do erro do tile (um lugar por modo de execução; cada um só guarda o `Throwable` e fecha o lote como `ERRO`/`MORREU`):
  1. `Trabalhador.java:143`: `trabalho.ticar(i)` na thread de região (`paralelo`);
  2. `Trabalhador.java:86`: morte da thread de região (`run`);
  3. `Ordenada.java:92`: `sombra_ordenada`;
  4. `Juncao.java:195`: resto rodado em série na junção;
  5. `Juncao.java:164`: adiados aplicados na junção.
  O tick do tile em si (`OrdenadaJogo.CONTEXTO.ticar`, `te.updateEntity()`) fica **fora** de `try`; os dois `catch` ali (`contextoTile`, `fimTileDoLote`) só envolvem código nosso [V].
- **Transporte:** o erro de uma operação delegada (por exemplo, a carga de chunk que a thread de região pede à principal) é apanhado em `Barreira.java:528` e relançado como o **mesmo objeto** na thread de região (`Barreira.java:782`). Chega à captura 1.
  O `callEvent` do Bukkit pedido por tile vai pelo mesmo caminho (`GanchosEventos.eventoBukkitNaFase` → `fp.delegar`); os `catch` de `GanchosEventos` (158, 168, 190) só envolvem a leitura da lista de ouvintes e `isAsynchronous` [V].
- **Decisão (ponto único):** todas as capturas viram `Juncao.Falha` em `Juncao.Resultado.falhas` (`Juncao.java:118,121,164-178,195`), e só `OrdenadaJogo.veredito` → `Juncao.decidir` (`OrdenadaJogo.java:462-486`) decide parar, rebaixar ou seguir.
  `veredito` **devolve** a exceção (não lança); `GanchosParalelo.fimLaco` a lança em `GanchosParalelo.java:313`. O `catch` de `GanchosParalelo.java:305` (erro nosso em volta de `fimDoLaco`) recupera o "parar" por `OrdenadaJogo.pararDeUltimoRecurso` (que chama `veredito` de novo) [V].
  Os `catch` de `OrdenadaJogo` 184-191, 331-351, 392, 401-404, 529-531 e 548 tratam erro **nosso** (emergência, log, crash report) e nunca decidem sozinhos [V].
- Os demais `catch (Throwable)` do pacote (`FaseParalela`, `GanchosParalelo` 187/220/237/278/321/341/474/511/873-928, `ColetaFatosJogo`, `Barreira` 655/1070/1086/1099, `Lote` 229, `Registro` 85, `Paralelo`/`ParaleloJogo` 61/144/440) envolvem log, foto, leitura de fatos ou guarda. Nenhum envolve `ticar` [V, li os trechos].
  O vigia (`hoshiestar/vigia/`) roda em thread própria e só marca o tile da vez (`Marcas.tile`, catch em `Marcas.java:95` só na leitura da config) [V]. Os `catch` de `NucleoVigia.java` não foram lidos um a um [NV], mas não estão na pilha do tick.
- Veredito: **único na decisão, não na captura.** O plano diz "a volta das tarefas de região na `FaseParalela`"; o lugar exato da decisão é `OrdenadaJogo.veredito`, alimentado pelas 5 capturas.
- O que o C precisa manter: (1) nenhum `catch` novo em volta de `ticar`/`l.ticar`/`te.updateEntity`; (2) a porta e a gravação, quando lançam dentro do tick de região, lançam o mesmo objeto, sem engolir nem embrulhar (o `Error` da opção (b) e o do "vai publicar" passam por `Barreira:528/782` e chegam à captura 1);
  (3) carga de chunk pedida por thread de região continua indo pela delegação do B (`Delegados`/`Barreira.executar`), nunca por uma espera própria da porta que apanhe a exceção; (4) se a porta tiver um `catch` para limpar o registro, ele relança o mesmo objeto (`finally` ou `catch`+`throw t`).

---

## O que muda no plano (docs/13)

### AJUSTES (texto exato a trocar)
1. **§5, tabela, linha 4 (Saída `CPS.unloadQueuedChunks`), coluna "Forma que não pode mudar":**
   trocar "o método só chama Guava e Forge nos bytes finais [V-pré]; o `SPEEDUP_CHUNK_UNLOAD` do Hodgepodge não está aplicado"
   por "nos bytes finais há um patch da DragonAPI (`STOPWORLDUNLOAD`: depois do primeiro `DimensionManager.shouldLoadSpawn`, só descarrega a dimensão se `playerEntities.isEmpty()`) e nenhum mixin; o `SPEEDUP_CHUNK_UNLOAD` do Hodgepodge não está aplicado [V, passo 1]. A porta não põe chamada a `shouldLoadSpawn` antes da original".
2. **§5, parágrafo de abertura:** trocar "`CPS.loadChunk(II,Runnable)`, `CIP.callStage2`, `CW.loadChunk(IIZ)`, `RF.write` e `AnvilSaveHandler.flush`. Só neles a porta pode pôr `try/finally`, variável e `return` novos. O passo 1 refaz a conferência no jar final."
   por "`CPS.loadChunk(II,Runnable)`, `CIP.callStage2`, `CW.loadChunk(IIZ)`, `RF.write`, `RF.getChunkDataInputStream`, `AnvilSaveHandler.flush`, `CS.unloadWorld` e `ACL.loadChunk` (`func_75815_a`) (jar final, passo 1 [V]). Só neles a porta pode pôr `try/finally`, variável e `return` novos."
3. **§3.4, tabela, linha `safeLoadChunk`:** trocar "(a) devolver o objeto, se um gancho `void` em `ACL.loadChunk` o registrar (a forma desse método é conferida no passo 1)"
   por "(a) devolver o objeto, registrado por um gancho `void` em `ACL.loadChunk` logo depois de ACL:91 (bytes finais só com código do fork, sem tabela de exceções [V, passo 1])";
   trocar "**(b) é proibida aqui:** o `catch (Exception)` de CPS:375-378 [V] engole o erro, devolve `null` e o chunk vira geração por cima do salvo (o contrário da 58d)"
   por "**(b) é proibida aqui:** um `Exception` é engolido em CPS:375-378 (devolve `null` e o chunk vira geração por cima do salvo, o contrário da 58d); um `Error` não é apanhado ali nem em `originalLoadChunk` (a faixa 152-168 só cobre CPS:246) e derruba o servidor pelo chamador [V, passo 1]";
   e trocar "**(a)** se o passo 1 achar a forma livre; senão **(c)**" por "**(a)** (forma livre confirmada no passo 1)".
4. **§3.4, "Regra geral da opção (b)":** depois de "Um `Exception` ali sumiria com a entidade em silêncio, e o chunk seria gravado sem ela." acrescentar
   "Na entidade o `Error` não basta: `Entity.readFromNBT` apanha `Throwable` e relança como `ReportedException` (`Entity.java:1749-1754`), que `EntityList.java:175` engole; e `Entity.java:1660` engole qualquer `Throwable` de `IExtendedEntityProperties.loadNBTData`. Nesses casos só a marca conferida no "vai publicar" protege [V, passo 1]."
5. **§13, passo 7, coluna de testes:** trocar "o erro da opção (b) passa pelo `catch (Exception)` de entidade e de tile, e o engolido por `catch (Throwable)` é pego no "vai publicar""
   por "o erro da opção (b) passa pelo `catch (Exception)` de tile; o de entidade vira `ReportedException` (`Entity.java:1749`) e é engolido em `EntityList.java:175`; esse, o de `Entity.java:1660` e o engolido por `catch (Throwable)` são pegos no "vai publicar"".
6. **§3.4, "O passo 1 lista os `catch` que engolem…":** trocar "O passo 1 lista os `catch` que engolem entre o pedido e o chamador; o passo 5 refaz a lista com as pilhas reais que o `contar` registrar."
   por "Lista do passo 1 (bytes finais [V]): engolem `Entity.java:1660` (`Throwable`), `EntityList.java:164/175` e `TileEntity.java:119/134` (`Exception`), CPS:375 (`Exception`) e `SimplePluginManager.java:523` (`Throwable`, só eventos Bukkit, que no caminho de carga saem depois da publicação); convertem `Entity.java:1749` (`Throwable` → `ReportedException`); relançam `EventBus.java:169-173/187-190` e CPS:248-256 (só a faixa de CPS:246); `ACL.loadEntities`, `ACL.loadChunk`, `CIP.callStage2` e `AE.finish` não apanham. Código de mod [NV]. O passo 5 refaz a lista com as pilhas reais que o `contar` registrar."
7. **§3.4, "Janela que sobra [D]":** trocar "O passo 1 confere se algum código da etapa 1 pede chunk."
   por "O passo 1 conferiu: nenhum pedido direto de chunk na etapa 1 (Hodgepodge `loadInFlight`/`findUnwritten` só mexe em mapas; os handlers do ChunkAPI só montam o chunk) [V]; pelos gerentes de dados do ChunkAPI [NV]. O agendador de geração do Hodgepodge pede chunk no tick do `PlayerManager`, não na etapa 1."
8. **§3.5:** trocar "Se o passo 1 achar outro chamador de `syncChunkLoad` (ou do `getSkipQueue` do AE) nos mods, o descarte só vale quando o pedido passou pelo ponto de troca (marca por thread posta antes de CPS:199); no resto, só conta."
   por "O passo 1 não achou outro chamador de `syncChunkLoad` nem de `getSkipQueue` nos mods (238 jars, jars aninhados incluídos) [V]; plugins [NV]. Por segurança, o descarte só vale quando o pedido passou pelo ponto de troca (marca por thread posta antes de CPS:199); no resto, só conta."
9. **§7, tabela, linha E3, coluna "O que acontece hoje":** depois de "chunk sem `Level` ou sem `Sections` também vira `null` (ACL:154-162) [V];" acrescentar
   "`RF.getChunkDataInputStream` devolve `null` calado com o cabeçalho dizendo que o chunk existe (setor fora do arquivo, tamanho inválido, compressão desconhecida, `IOException`: RF:113-163) e isso parece "não existe" [V, passo 1];".
10. **§7, última linha:** trocar "Detalhe a conferir no passo 1: como saber "estava no disco" sem ler por fora do Hodgepodge (R9) [NV]."
    por "Como saber "estava no disco" (passo 1): pelo cabeçalho do próprio `RegionFile` (`chunkExists`/`isChunkSaved`, RF:109-110 e 287-288, deslocamento ≠ 0, em memória), consultado só no ramo que falhou: de preferência dentro de `getChunkDataInputStream` (forma livre), nos `return null` com deslocamento ≠ 0, sob o monitor do arquivo; mais o `catch` de CIP:23, os `return null` de ACL:154-162 e o `catch` de CPS:375. Marca só se a cópia não veio da lista pendente nem da em voo. Nenhum byte de chunk é lido por fora [V no código; D o desenho]."
11. **§6.2, item 2:** trocar "(como a versão anda junto do NBT sem mudar o `PendingChunk`: passo 8; o mapa de versões só guarda coordenadas em trânsito)"
    por "(a versão anda pela identidade do objeto NBT: ele nasce novo em cada `saveChunk` (ACL:216) e o mesmo objeto passa por `PendingChunk` (ACL:241/247), `writeNextIO` (ACL:265) e `writeChunkNBTTags` (ACL:287); o Hodgepodge já usa essa identidade em `clearInFlight` [V, passo 1]. Mapa por identidade NBT → versão sob `syncLockObject`, e um valor por thread posto em `writeNextIO` antes de `writeChunkNBTTags` e lido em `RF.write`, mesma thread [D]; o mapa de versões só guarda coordenadas em trânsito)".
12. **§6.2, item 1, depois de "Nenhuma mudança na forma de `getChunkDataOutputStream` (R14).":** acrescentar
    "Em `writeNextIO`, nenhuma chamada nova a `List.remove(int)` (o `@Redirect markInFlight` do Hodgepodge casa essa chamada); em `addChunkToPending`, nenhuma chamada nova a `queueIO` (redirect `queueDrain`); em `chunkExists`, a porta não guarda o `ChunkCoordIntPair`, que é um objeto reaproveitado do Hodgepodge (`chunkExistsReusable`) [V, passo 1]."
13. **§6.2, item 4:** trocar "Isso cobre a corrida que já existe entre a principal (`saveExtraData`) e a File IO Thread (antigo item 8) e a tentativa final."
    por "Isso cobre a tentativa final e qualquer segundo gravador (antigo item 8). No fork de hoje a principal não drena a fila de gravação: o `CommandSaveAll` não é registrado (`ServerCommandManager.java:88-94`, comentado) e o `save-all` do Bukkit só chama `saveAllChunks(true)`, que não drena [V, passo 1]. Plugin que chame `saveChunkData` [NV]."
    E no **§13, passo 8, testes:** trocar "**dois gravadores** (parada)" por "**dois gravadores** (parada, com a tentativa final) e um segundo gravador na principal (`saveChunkData` chamado por teste, como faria um plugin)".
14. **§13, passo 5, testes de bytecode:** depois de "nenhum `astore`, `return` nem **entrada nova na tabela de exceções** nos métodos do R14;" acrescentar
    "âncoras da DragonAPI intactas: primeira chamada a `shouldLoadSpawn` em `unloadQueuedChunks`, primeiro `invokestatic GameRegistry.generateWorld` em `populate`, primeira chamada de nome `generate` em `generateWorld` (comparação exata; se falha, a DragonAPI lança `NoSuchASMMethodInstructionException`); `RF.write` e `RF.getChunkDataInputStream` sem código de mod (`MixinRegionFile` do Hodgepodge excluído com Bukkit); o teste não casa por nome sintético do Mixin nem por SHA da classe final (mudam a cada boot);".
    E no **§13, passo 10:** trocar "tempo por `IWorldGenerator` (onde o passo 1 disser que dá)"
    por "tempo por `IWorldGenerator` em `GameRegistry.generateWorld` (patch no fork): chamada `void` antes de `generator.generate(...)` (GameRegistry.java:137, recebe o gerador) e outra depois (linha 139), com nomes diferentes de `generate`, sem `return` nem `try/finally` novos; exceção do gerador fecha a medição no próximo "antes" ou no "pronto" da porta".
15. **§6.1, chunk grande demais:** trocar "na cópia o `enableOversizedChunk` está `true` (`/srv/hoshie/base-68/Crucible.yml:92`) [V-pré]"
    por "o padrão no fork é `true` (`CrucibleConfigs.java:137`, lido em RF:19); o valor efetivo na cópia não é premissa do plano (passo 1)".

Conferência dos textos: cada trecho "trocar" acima aparece **exatamente uma vez** em `docs/13-plano-degrau-c.md` depois de juntar os espaços (script `python3` que normaliza `\s+` e conta).
Os trechos dos AJUSTES 2, 6, 8, 11 e 13, e o da pergunta da issue #15, **quebram linha** no arquivo: quem aplicar deve casar ignorando a quebra [V].

### DESENHO / decisão do admin
- Nenhum achado muda o desenho das §3.4 ou §6.2. As opções (a), (b) e (c), o M1, a versão, a marca do "vai publicar" e a quarentena continuam de pé; os fatos acima só fixam lugar, nome, lista e teste.
- **Pergunta ao admin (issue #15; a §17 manda devolver se o ponto não for único):** hoje a **decisão** sobre o erro do tick de uma região é única (`OrdenadaJogo.veredito` → `Juncao.decidir`, lançada em `GanchosParalelo.java:313`), mas a **captura** acontece em 5 lugares, um por modo de execução (`Trabalhador.java:143` e `:86`, `Ordenada.java:92`, `Juncao.java:164` e `:195`), todos alimentando a mesma lista `Juncao.Resultado.falhas`.
  - Opção 1 (recomendada): aceitar `OrdenadaJogo.veredito` como "o ponto único" da decisão 59c. O C só promete não criar sexto lugar nem decidir fora dele. Nada muda no núcleo do B (51d).
    Texto da §17 nesse caso: trocar "(hoje, a volta das tarefas de região na `FaseParalela` do Degrau B)" por "(hoje: as capturas `Trabalhador.java:143` e `:86`, `Ordenada.java:92`, `Juncao.java:164` e `:195` só guardam o erro como `Juncao.Falha`; a decisão é uma só, em `OrdenadaJogo.veredito` → `Juncao.decidir`, `OrdenadaJogo.java:462-486`, lançada em `GanchosParalelo.java:313`; o erro de operação delegada volta à thread de região como o mesmo objeto, `Barreira.java:528/782`)".
  - Opção 2: exigir captura única. Isso é mudança no núcleo do B (fora do C e contra a 51d) e fica para depois do 1.0, junto da issue #15.

---

## Apêndice: script usado em (a) e (b)
O script (`meth.py`, compara `javap -c -p` de cada `__NNN_*.class` com o estágio anterior) está no relatório fora do repositório.

## O que não foi verificado
- Código de mod chamado transitivamente: ouvintes, gerentes de dados do ChunkAPI, `DeepDataManager.isNewer`, `BellowAPI.getMinY`, geradores de terceiros, `IWGWatcher.canIWGRun`, mixin `praesidium_evolutionis readInject` (conteúdo).
- Jars de `plugins/` e arquivos de `config/` (proibido abrir). Plugin que chame `syncChunkLoad`, `regenerateChunk` ou `loadChunk(x,z,false)`.
- Qual arquivo o script do item (i) leu e o valor efetivo de `enableOversizedChunk`/`loadChunkOnRequest` na cópia (só o padrão `true` do código foi visto).
- Se alguma das 23 classes com `func_104112_b` nos mods **chama** `saveExtraData` (só sei que o nome aparece); se algum plugin chama `saveChunkData`; o efeito da chave `replace-commands` do Spigot sobre o `save-all`.
- Se `llibrary` e `sampler` leem arquivos de região por fora usando `chunkSaveLocation`.
- Os `catch` de `hoshiestar/vigia/NucleoVigia.java` (thread própria, fora da pilha do tick).
- Dono do mixin de `CS.createBossBar` e do transformador `S013 rfb-modern-java.uuid` (sem relação com a porta).
- A chave que liga o `ChunkInitProfilingHooks` da DragonAPI (hoje não aplicado) e o significado das strings do `sampler`.
- O índice exato do `ASTORE` que o patcher `CHUNKGENERATIONEVENT` procura (vi `getLastInsn(…, ASTORE, …)`; o argumento não apareceu no meu filtro). O plano já proíbe `astore_3` novo, então não muda nada.
- Tipo concreto do `executor` do `CraftScheduler` em tempo de execução (só bytes + javadoc).
- Desenhos marcados [D] em (e), (g) e (k): nada foi testado; são para os passos 8, 9 e 10.
- Nada de (h) foi reproduzido: a ausência do segundo gravador vem só da leitura do código.
