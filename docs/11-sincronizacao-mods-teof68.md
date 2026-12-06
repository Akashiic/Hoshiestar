# Sincronização da lista de mods do servidor com o cliente TEOF-6.8

Data: 2026-12-05. Pedido do admin: levar para o servidor os mods novos e as versões novas do
cliente TEOF-6.8, menos os mods só de cliente. Decisão 56 do `PROGRESSO.md`.

Nenhum jar, config ou senha está no Git. Os jars ficam só nas cópias de teste
(`/srv/hoshie/base-antiga` = lista antiga, `/srv/hoshie/base-68` = lista nova), fora do repositório.
Nada foi apagado: o que saiu foi movido para `mods-REMOVIDOS-HOSHIESTAR/` dentro da cópia.

## 1. Resumo

| | Antes (pacote do servidor) | Depois (base-68) |
|---|---|---|
| Arquivos em `mods/` (jar/zip/litemod) | 227 | 238 (240 da sincronização menos o JourneyMap e o TrackingFix dele, que ficam fora por decisão do admin, §9) |
| Mods com versão trocada | | 19 |
| Mods novos | | 13 |
| Mods só do servidor (mantidos) | 35 | 35 |

Comparação feita pelo `coletor` (Haiku 5.5) com SHA-256 de cada arquivo; classificação por lado lida no
bytecode de cada jar (`@Mod`, `acceptableRemoteVersions`, `@SideOnly`, seção `client` do mixin).
Planilha e relatório completos ficam fora do Git, em `/srv/hoshie/comparacao/` (`comparacao.csv`,
`classificacao.md`), porque citam caminhos da máquina de teste.

Contagens da comparação: 173 iguais (mesmo SHA-256), 19 com versão diferente, 35 só no servidor,
37 só no cliente (servidor 227 = 173 + 19 + 35; cliente 229 = 173 + 19 + 37).

## 2. Versões trocadas (19)

A versão do cliente entrou; a antiga foi para `mods-REMOVIDOS-HOSHIESTAR/` (o GTNHLib 0.11.54 está em `teste-sem-ftb/gtnhlib-0.11.54.jar.reserva`, mesmo SHA-256).

| Mod | Antes | Depois |
|---|---|---|
| Ars Magica 2 (AM2.5-LTS) | CR40 | CR-46 (mesma string de versão `1.6.7`) |
| AM2 PlayGround | CR2 | CR3 (mesma string de versão `0.12.1`) |
| Avaritia | 1.99 | 2.0.1 |
| CodeChickenCore | 1.4.17 | 1.5.2 |
| Draconic Evolution | 1.5.33-GTNH | 1.5.37-GTNH |
| IndustrialUpgrade | 2.5.21 | 2.5.21 (mesmo nome e versão, bytes diferentes) |
| NotEnoughItems | 2.8.125-GTNH | 2.9.17-GTNH |
| Omni Pipes | v3 | V6 (mesma string de versão `1.5-ultimate`) |
| TwilightForest | 2.7.39 | 2.8.3 |
| akashicfm | bffcade | 27e0570 |
| akashicmixer | 01be1dc | 13ba41c |
| Applied Energistics 2 | rv3-beta-1093-GTNH | rv3-beta-1104-GTNH |
| Et Futurum Requiem | 2.6.64-GTNH | 2.7.6-GTNH |
| futura3d | 0.1.0-dev-1c242cb | dd33b7b |
| GTNHLib | 0.11.54 | 0.12.11 |
| Hodgepodge | 2.7.219 | 2.8.10 |
| kunftig | 0.1.0-dev-8349814 | 2bb00b3 |
| Thaumic Energistics | 1.7.58-GTNH | 1.8.1-GTNH |
| BaublesExpanded (pasta `1.7.10/`) | 2.2.26-GTNH | 2.3.2-GTNH |

Quatro pares (AM2.5-LTS, am2pg, IndustrialUpgrade, Omni Pipes) têm a mesma string de versão com bytes
diferentes: o handshake do FML não acusa servidor e cliente diferentes nesses quatro.

## 3. Mods novos no servidor (13)

| Mod | Por quê |
|---|---|
| Ex-Nihilo 1.38-52, exastris, excompressum | conteúdo dos dois lados (blocos e itens); os dois últimos dependem do Ex-Nihilo |
| WirelessCraftingTerminal 1.13.0 | conteúdo dos dois lados (AE2) |
| akashaquestui 1.3.0 | o servidor decide permissão de edição de quest |
| ftblibrary, ftbteams, ftbchunks (dev) | conteúdo dos dois lados (times e claims); exigem GTNHLib ≥ 0.12.11 |
| pooltable 1.7.1.1, ryoikitenkai | conteúdo dos dois lados |
| Akashic-Praesidium-LogicalSide-Guard 1.0.1 | opcional no servidor; roda dos dois lados |
| InventoryTweaks 1.59 (asie) | opcional no servidor (ordenação pelo servidor) |
| oceanwaves | opcional; com ele no servidor as ondas ficam iguais para todos |

## 4. Mods do cliente que não foram para o servidor

**Só de cliente (20, não vão por regra):** ThePatcher, AkashInvButtons, os três Heap-Fix do Angelica e do
ChromatiCraft, ChromaPlayerApiPreloadFix, ChromatiCraft-SoundReload-Fix, End-Sky-Fix, Leveza,
ReactorCraft-PTBR-Format-Fix, SplashThreadCompat, Void-Sky-Fix, AkashicBackpackCompat, AkashicCinematicMenu,
AkashicDisconnectFix, AkashicNEIArcaneShapelessFix, ReAuth, Angelica, cruciblerpf,
`carpentersblocks/CarpentersBlocksCachedResources.zip`.

**Entraram e saíram porque quebram o servidor (4). Decisão do admin (2026-12-06): os quatro ficam fora do servidor.**

| Mod | O que aconteceu no boot da cópia de teste | Log guardado na cópia |
|---|---|---|
| AkashicChromaticExpansion 1.33.2 | o servidor dedicado cai: na construção do mod ele cita uma classe que só existe no cliente | `console-boot3-chromaexp.log` |
| betterp2p 1.5.0 | pede o mod `forgelin` (`required-after`), que não está em nenhuma das duas pastas | não chegou a boot próprio (dependência faltando, lida no jar) |
| jarjar 0.3.7-beta | plugin do RFB; no servidor dá `IllegalAccessError` no boot | `console-boot1-jarjar.log` |
| archaicfix 0.8.0 | o mixin dele espera a tabela de variáveis locais do `World` original e não aceita o `World` do Crucible | `console-boot2-archaicfix.log` |

jarjar e archaicfix são opcionais (o cliente entra sem eles no servidor). ChromaticExpansion e betterp2p
são de conteúdo: o cliente que tem esses mods entra mesmo assim (mod só do cliente faltando no servidor é
aceito pelo FML), mas o conteúdo deles não funciona no servidor. ChromaticExpansion é mod do admin: fica fora
por enquanto e volta quando a classe de cliente for tirada da construção (o admin manda o repositório;
pendência 27).

## 5. Mods só do servidor (35): todos ficaram

Os 35 são só de servidor: os 20 que têm `@Mod` aceitam qualquer versão do outro lado
(`acceptableRemoteVersions="*"`), os outros 15 não têm `@Mod`, e nenhum registra bloco, item ou entidade.
Lista: os mods `Akashic-*` de correção de servidor, BCLForgeLib, BukkitBridge, EventHelper, FoamFix,
akashicbigdimlogin, lwjgl3ify, spark e wPatcher (tabela B de `/srv/hoshie/comparacao/classificacao.md`).
Nenhum foi perguntado ao admin, porque nenhum precisa estar no cliente. Exceção: o
`Akashic-JourneyMap-Crucible-TrackingFix` saiu junto com o JourneyMap (decisão do admin, §9).

## 6. Plugins removidos e segredos trocados (só na cópia de teste)

Movidos para `plugins/!DISABLED-HOSHIESTAR/` por `scripts/prepare-test-env.sh` (a lista e o motivo de cada um
ficam em `HOSHIESTAR-TEST-ENV.txt` na cópia):

- pedidos pelo admin: CastleOfStone, BungeeGuard;
- falam com serviço de fora ou de rede: DiscordSRV e Akashic-DiscordSRV-Legacy-NMS-Fix (bot do Discord),
  LiteBans (banco e webhooks), NuVotifier (porta de votos), PixCraft e PixelVip (pagamento), mRedeem (loja),
  StatsAPI e pvpstats (banco de fora), ProtocolObelisk (rota do proxy Velocity);
- atrapalham o teste: FinalConsoleFilter (esconde log), ClearLagg (apaga item), Broadcast e LiteAnnouncer
  (mensagens no chat).

Ajustes: LuckPerms de MySQL para H2 local; gateway de voz em `127.0.0.1`; `akashicfm` sem instalar
ferramentas sozinho. O agente Java `Akashic-RGB-Transport` não é carregado (depende do proxy).

Segredos: um script fora do repositório troca o valor de toda chave com nome de senha, token, segredo,
chave de API, webhook ou URL `jdbc` por `FAKE-HOSHIE`, e só imprime arquivo e nome da chave, nunca o valor.
Na `base-68`: 47 valores trocados em 24 arquivos de `config/`, `plugins/` e da raiz. A `base-antiga`
passou pelo mesmo script. Nenhum valor foi lido para a conversa nem saiu da máquina.

## 7. Travas SHA-256 que a lista nova quebra

As correções embutidas no `server.jar` só ligam se o jar ou a classe do mod tiver o SHA-256 esperado; com
outro, a correção é recusada (fecha segura) e o servidor segue sem ela. Com as versões novas:

| Trava | Onde | Mod |
|---|---|---|
| jar inteiro | `Travas.java` (Degrau B, `paralelo`) | Hodgepodge 2.8.10, Et Futurum 2.7.6, AM2.5-LTS CR-46 |
| classe `am2.AMEventHandler` | `ArsMagica.java` (`SHA_EVENTOS`) | AM2.5-LTS CR-46 |

As travas de classe de BetterQuesting, ChromatiCraft e Mekanism não foram recalculadas; esses mods
não mudaram de versão (são iguais por SHA-256), então devem seguir batendo (não verificado).

Todos esses recursos estão desligados por padrão, por isso o boot não mostra recusa. Antes de ligar
qualquer um com a lista nova, refazer o veredito do mod novo (as guardas do Degrau B e o m5 dependem do
código do Hodgepodge e do Et Futurum) e trocar a trava. Pendência 25.

## 8. Provas

| Prova | Resultado |
|---|---|
| Boot da lista antiga (`base-antiga`, Java 21, 5G) | "Done" em 66 s, `stop` limpo |
| Boot da lista nova com JourneyMap (`base-68`, 5G) | "Done"; no `stop` o salvamento do mundo **aborta** (§9) |
| Boot da lista nova sem JourneyMap (238 em `mods/`, 5G) | "Done" em 47 s; `stop` limpo, todas as dimensões salvas |
| Cliente TEOF-6.8 real (Java 8, xvfb), com JourneyMap no servidor | passa o handshake e entra; **é expulso uns 4 s depois** (§9) |
| Cliente TEOF-6.8 real, sem JourneyMap no servidor | entra, passa a conferência de hash do DragonAPI, fica 3,5 min; `list` mostra 1 jogador online |
| `servidor/test.sh` (modo rápido, mods da lista antiga) | saída 0, "TODOS OS TESTES PASSARAM" |
| `servidor/test.sh` (modo rápido, mods da lista nova) | antes: saída 1, só o `arsmagica.bash` falhava (trava CR40). Depois da trava nova (2026-12-06, aceita CR40 e CR-46): saída 0 nas duas listas |

## 9. Problema achado: JourneyMap e o DataFixerUpper

O GTNHLib 0.12.11 (exigido pelos ftb* e pelo Hodgepodge 2.8.10, que usa `IBlockWithOutlineShape`; com o
0.11.54 o boot cai, então tirar os ftb* não basta para voltar ao 0.11.54) baixa no boot o `DataFixerUpper-J8 10.0.21`. O JourneyMap 6.0.2 traz dentro do próprio jar uma
cópia mais velha das mesmas classes (`com.mojang.serialization`). No servidor só uma cópia vale; ganha a do
GTNHLib. Quando o jogador entra, o JourneyMap manda os waypoints globais e chama
`DataResult.success` do jeito antigo: `IncompatibleClassChangeError`. O barramento de eventos do FML
repassa o erro, a conexão cai com "A fatal error has occured, this connection is terminated".

**Pior: o mesmo erro aborta o salvamento do mundo na parada.** Ao salvar, o `GlobalWaypointData` do
JourneyMap passa pelo mesmo codec; no `stop` o log mostra "Saving chunks for level 'world-test'/Overworld"
e logo "Exception stopping the server" com o mesmo `IncompatibleClassChangeError`. Perde-se o que mudou
desde o último autosave. Não verificado se o autosave periódico também quebra (provável: mesmo caminho).

Isso acontece também na produção se ela receber o GTNHLib 0.12.11 com o JourneyMap 6.0.2 (os jars da
produção não foram conferidos). Sem o JourneyMap no servidor, o cliente entra e a parada salva tudo (§8).
Saídas (decisão do admin): (a) JourneyMap com a cópia do DFU renomeada dentro do jar dele (correção
embutida no `server.jar` com trava SHA-256, ou jar novo do autor); (b) tirar o JourneyMap do servidor
(perde os recursos de servidor dele; o cliente com JourneyMap entra igual). Desligar só o envio de
waypoints não resolve, porque o salvamento passa pelo mesmo codec.

**Decisão do admin (2026-12-06): opção (b), JourneyMap fora do servidor** (junto com o
`Akashic-JourneyMap-Crucible-TrackingFix`, que só serve a ele). A opção (a) ficou para depois do 1.0, na
issue #14 (enhancement).

## 10. O que não foi verificado

- Risco de perder ou duplicar item ou bloco ao trocar versões de mods de conteúdo (AE2, Omni Pipes,
  IndustrialUpgrade, AM2, Avaritia, TwilightForest...) num mundo que já existe: não avaliado. O teste foi
  num mundo novo.
- Os perfis e medições antigos do `DIAGNOSTICO.md` foram feitos com a lista antiga (227 mods no pacote,
  292 carregados); não foram refeitos.
- Os mods opcionais novos (Praesidium, InventoryTweaks, oceanwaves) só foram vistos no boot, não em jogo.
