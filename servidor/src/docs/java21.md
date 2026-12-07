# Pacote Java 21 (`hoshiestar.j21`, bytecode 65): Degrau C, passo 4, parte A

Estado: só a infraestrutura de build e a fachada. Nenhum recurso do servidor usa ainda o pacote além de uma classe de prova
(`hoshiestar.j21.Sonda`). O núcleo da porta (parte B) e os adaptadores que citam o Minecraft (passo 5, com SpecialSource)
vêm depois.

## Onde fica cada coisa

| O quê | Onde | Bytecode |
|---|---|---|
| Fontes do pacote 65 | `servidor/src/main/java21/hoshiestar/j21/` (fora do source set do Crucible: o javac 8 e o `ReobfExceptor` nunca as veem) | 65 |
| Montagem | `servidor/src/main/java21/montar.bash`, chamado pela task Gradle `hoshieJ21` (patch 0039, `build.gradle.kts`): `javac 21 --release 21`, classpath só com `hoshiestar/ponte21` | 65 |
| No jar | `packageServer` leva `build/j21/classes` **depois** do reobf; o `obfuscateJar` nunca lê classe 65 | 65 |
| Fachada | `hoshiestar.ponte21.Ponte21` e `Sonda21` (`src/main/java/`, passa pelo reobf como o resto) | 52 |
| Exclusão dos transformadores | `CrucibleCoremodHook`: `addTransformerExclusion("hoshiestar.j21.")` (patch 0039). Só esse prefixo: a `ponte21` é 52 e precisa da tradução de nomes do FML | 52 |
| Testes | `servidor/src/test/j21/` (rodam só na JVM 21; provam o `server.jar` final) | 52 e 65 |

Regras: nenhum gancho de correção (`ResolvedorDeGanchos`) dentro de `hoshiestar.j21` (o leitor ASM5 não lê classe 65 com
classe aninhada); nenhuma classe `hoshiestar/*` fora de `hoshiestar/j21/` pode sair diferente de 52 (o `TesteJ21` falha se sair);
o código 65 não cita o Minecraft (o classpath da montagem não o tem: não compila).

## Interruptor `j21.ligado` (padrão false)

Nome escolhido pelo implementador (a seção 11 do plano não trazia a chave do Java 21; o plano chama de `hoshie.j21`).
`Ponte21.iniciar(j21.ligado)` roda **uma vez**, no registro da porta (boot, sem trava):
- desligado: nenhuma classe nem recurso `hoshiestar.j21.*` é pedido ao class loader; a porta (se `porta.ligado: true`) recusa
  ligar, com o motivo no log do boot e em `hoshie porta estado` (linhas "j21.ligado", "recusas do boot" e `porta recusa ligar`);
- ligado, mas a classe 65 ausente ou que não carrega (jar sem o pacote, JVM anterior ao 21): mesma recusa, com o erro no motivo.
A recusa desliga a porta (comportamento original); não é a recusa de modo forte (que deixa o mundo em `contar`).
