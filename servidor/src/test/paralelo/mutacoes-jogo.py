#!/usr/bin/env python3
# Hoshiestar - prova dos testes dos adaptadores do jogo do paralelo (passo 4: OrdenadaJogo, GanchosAdiados,
# GanchosEventos), pedida pela revisao do passo 4 (I1): um defeito posto de proposito por vez, e os testes
# TesteAdiadosJogo (ligado e desligado) e TesteFaseJogo tem de reclamar de cada um.
#
# Uso: python3 mutacoes-jogo.py <workspace> <pasta libraries/ de um servidor> <pasta de saida> [filtro]
#   filtro (opcional): so os defeitos cujo nome comeca com ele (ex.: G21, R, P).
#   Precisa do build rapido ja feito no workspace (eclipse/cauldron/build/classes/java/main). Nunca escreve no workspace:
#   cada defeito e compilado numa sobreposicao das classes do build dentro da pasta de saida. De 5 a 60 s por defeito
#   (os testes rodam do mais rapido ao mais lento e param no primeiro que reclama); uns 15 a 20 min ao todo.
# Saida 0 = todos os defeitos foram pegos.
#
# Passo 6: os defeitos P01 a P41 sao postos na ligacao do modo paralelo (FaseParalela, Lote, Juncao, ParaleloJogo,
# Delegados e as guardas ativas) e tem de ser pegos por TesteFaseParalela, TesteJuncao (sem Minecraft), TesteParaleloJogo
# (classes reais) ou TesteParaleloBytecode. Um defeito pode mexer em mais de um arquivo (lista de trocas).
# Revisao do passo 6: P42 a P51 (o reinicio pelo script e a regra de parada, o prazo unico, a parada antes da primeira fase,
# a operacao delegada fora do monitor, o diagnostico com a fase fechada, o injetar prender). Um arquivo com "/" no nome e lido a partir de
# src/main/java (ex.: org/spigotmc/RestartCommand.java); a pasta dele e copiada na sobreposicao, nunca escrita no build.
#
# Veio do roteiro do revisor do passo 4 (15 defeitos que escapavam de todos os testes isolados), dos 12 pontos que a
# segunda revisao achou sem teste (R01 a R34, fechados no passo 6), mais os do que a
# revisao disse que faltava: os dois sons com entidade, evento assincrono e com ouvinte no callEvent, tick agendado em
# chunk ausente, retorno do crash ('parar' engolido, m1) e a reconferencia forte sem olhar o chunk.
import glob, os, shutil, subprocess, sys

W, LIBS, OUT = sys.argv[1], sys.argv[2], os.path.abspath(sys.argv[3])
FILTRO = sys.argv[4] if len(sys.argv) > 4 else ""
B = W + "/eclipse/cauldron/build/classes/java/main"
SRC = W + "/src/main/java/hoshiestar/paralelo/"
J8 = os.environ.get("JAVA8_HOME", "/usr/lib/jvm/java-8-openjdk-amd64") + "/bin/"  # so o javac
# Hoshiestar (decisao 51): os testes rodam no JDK 21 (o servidor roda no 21); o javac 8 so compila
J21 = os.environ.get("JAVA21_HOME", "/usr/lib/jvm/java-21-openjdk-amd64") + "/bin/"
if not os.path.exists(J21 + "java"):
    sys.exit("falta o JDK 21: " + J21 + "java")
LIB = ":".join(sorted(glob.glob(LIBS + "/**/*.jar", recursive=True)))

M = [
 ("G01 despacho nao pergunta ao firewall", "OrdenadaJogo.java", "if (fw != null && !Boolean.TRUE.equals(fw.invoke(null, te, w))) {", "if (false && fw != null && !Boolean.TRUE.equals(fw.invoke(null, te, w))) {"),
 ("G02 firewall diz nao e o tile vai para o lote assim mesmo", "OrdenadaJogo.java", "            GanchosParalelo.PAINEL.barradosNoDespacho++;\n            return true;", "            GanchosParalelo.PAINEL.barradosNoDespacho++;"),
 ("G03 reconferencia sem isInvalid", "OrdenadaJogo.java", "            if (te.isInvalid()) {\n                return false;\n            }\n            World w = te.getWorldObj();", "            World w = te.getWorldObj();"),
 ("G04 reconferencia forte nao olha o mapa do chunk", "OrdenadaJogo.java", "            if (!serie) {\n                return true;\n            }", "            if (true) {\n                return true;\n            }"),
 ("G05 lotes sujos nao sao marcados (rodam como limpos)", "OrdenadaJogo.java", "                if (Registro.sujo(l.regiao)) {", "                if (false && Registro.sujo(l.regiao)) {"),
 ("G06 evento de bloco adiado e perdido", "GanchosAdiados.java", "                w.addBlockEvent(x, y, z, b, evento, dado);", "                // perdido"),
 ("G07 evento de bloco adiado com x e z trocados", "GanchosAdiados.java", "                w.addBlockEvent(x, y, z, b, evento, dado);", "                w.addBlockEvent(z, y, x, b, evento, dado);"),
 ("G08 som adiado aplicado duas vezes", "GanchosAdiados.java", "                w.playSoundEffect(x, y, z, som, vol, tom);", "                w.playSoundEffect(x, y, z, som, vol, tom);\n                w.playSoundEffect(x, y, z, som, vol, tom);"),
 ("G09 tick agendado adiado vira func_147446_b", "GanchosAdiados.java", "                w.scheduleBlockUpdateWithPriority(x, y, z, b, atraso, prioridade);", "                w.func_147446_b(x, y, z, b, atraso, prioridade);"),
 ("G10 adia tambem fora da thread do servidor", "GanchosAdiados.java", "return l != null && Thread.currentThread() == Guardas.servidor ? l : null;", "return l;"),
 ("G11 politica: parar ignorado (nunca devolve o crash)", "OrdenadaJogo.java", "                return crash(c);", "                crash(c);\n                return null;"),
 ("G12 juncao roda com a fase ainda MONTANDO", "OrdenadaJogo.java", "                Guardas.fase = Guardas.FECHADA; // juncao: em serie, como depois da barreira (o portao nao segura mais)\n", ""),
 ("G13 emergencia esquecida no erro nosso do despacho", "OrdenadaJogo.java", "                res = emergencia(lotes, \"erro no nosso codigo no despacho deste tick\");", "                res = new Juncao.Resultado();"),
 ("G14 callEvent sem ouvinte pulado tambem para evento assincrono", "GanchosEventos.java", "            return !e.isAsynchronous();", "            return true;"),
 ("G15 nao descarregar: adiado nao aplica nada", "GanchosAdiados.java", "                cps.loadChunk(x, z);", "                // nada"),
 ("G16 callEvent pulado tambem com ouvinte", "GanchosEventos.java", "        if (!Guardas.loteAberto || quem != Guardas.SERVIDOR || ouvinte) {", "        if (!Guardas.loteAberto || quem != Guardas.SERVIDOR) {"),
 ("G17 tick agendado B adiado vira scheduleBlockUpdateWithPriority", "GanchosAdiados.java", "                w.func_147446_b(x, y, z, b, atraso, prioridade);", "                w.scheduleBlockUpdateWithPriority(x, y, z, b, atraso, prioridade);"),
 ("G18 som na entidade adiado e perdido", "GanchosAdiados.java", "                w.playSoundAtEntity(e, som, vol, tom);", "                // perdido"),
 ("G19 som perto-menos adiado com volume e tom trocados", "GanchosAdiados.java", "                w.playSoundToNearExcept(p, som, vol, tom);", "                w.playSoundToNearExcept(p, som, tom, vol);"),
 ("G20 crash-report que nao monta derruba a politica (m1)", "OrdenadaJogo.java", "            e.addSuppressed(t);\n            return e;", "            throw new IllegalStateException(t);"),
 ("G21 reconferencia forte nao confere se o chunk existe", "OrdenadaJogo.java", "            if (cps == null || !cps.chunkExists(cx, cz)) {", "            if (cps == null) {"),
 ("G22 som adiado nao aplicado na juncao (lote limpo)", "GanchosAdiados.java", "                w.playRecord(disco, x, y, z);", "                // perdido"),
 # segunda revisao do passo 4 (n2): os 12 pontos dos adaptadores que escapavam dos testes (lista do revisor, mut-rev2.py)
 ("R01 firewall perguntado com mundo nulo", "OrdenadaJogo.java", "fw.invoke(null, te, w))", "fw.invoke(null, te, null))"),
 ("R02 firewall ilegivel vira 'sem firewall' (fail-open)", "OrdenadaJogo.java", "            if (erro != null) {\n                throw new IllegalStateException(\"firewall presente e \" + erro);\n            }\n", ""),
 ("R04 invariante da fase nunca conferido", "OrdenadaJogo.java", "if (!dif.isEmpty() && Registro.violacoesTick == 0) {", "if (false && !dif.isEmpty() && Registro.violacoesTick == 0) {"),
 ("R05 erro nosso NA FASE: sem emergencia (tiles ficam sem ticar)", "OrdenadaJogo.java", "                e = emergencia(lotes, \"erro no nosso codigo na fase\");", "                e = new Juncao.Resultado();"),
 ("R07 rebaixar nao marca a dimensao", "OrdenadaJogo.java", "        if (a == Juncao.Acao.REBAIXAR) {", "        if (false) {"),
 ("R09 ticar do lote sem abrir o contexto do tile", "OrdenadaJogo.java", "                    GanchosParalelo.contextoTile(te.getWorldObj(), te, Guardas.regiaoAberta);", "                    // nada"),
 ("R10 ticar do lote sem fechar o contexto do tile", "OrdenadaJogo.java", "                    GanchosParalelo.fimTileDoLote();", "                    // nada"),
 ("R19 efeito adiado perde o jogador (vira null)", "GanchosAdiados.java", "w.playAuxSFXAtEntity(p, id, x, y, z, dado);", "w.playAuxSFXAtEntity(null, id, x, y, z, dado);"),
 ("R27 callEvent pulado sem lote aberto (modo sombra, contexto de tile aberto)", "GanchosEventos.java", "if (!Guardas.loteAberto || quem != Guardas.SERVIDOR || ouvinte) {", "if (quem != Guardas.SERVIDOR || ouvinte) {"),
 ("R28 callEvent pulado tambem para thread estranha", "GanchosEventos.java", "if (!Guardas.loteAberto || quem != Guardas.SERVIDOR || ouvinte) {", "if (!Guardas.loteAberto || ouvinte) {"),
 ("R29 callEvent: erro ao ler ouvintes conta como 'sem ouvinte'", "GanchosEventos.java", "boolean ouvinte = true; // na duvida", "boolean ouvinte = false; // na duvida"),
 ("R34 lote sujo marcado mas juncao com fase MONTANDO na emergencia", "OrdenadaJogo.java", "        GanchosParalelo.PAINEL.emergencias++;\n        Guardas.fase = Guardas.FECHADA;", "        GanchosParalelo.PAINEL.emergencias++;"),

 # passo 6: a ligacao do modo paralelo. FaseParalela (sem Minecraft)
 ("P01 pedido delegado sem declarar o monitor do gerenciador de plugins", "FaseParalela.java", "original, jogo), monitor, sujar);", "original, jogo), null, sujar);"),
 ("P02 portao sem declarar o monitor do gerenciador de plugins", "FaseParalela.java", "int como = b.portao(monitor);", "int como = b.portao(null);"),
 ("P03 a fase abre sem o monitor do gerenciador de plugins", "FaseParalela.java", "        if (m == null) {\n            motivo = \"monitor do gerenciador de plugins ausente", "        if (false) {\n            motivo = \"monitor do gerenciador de plugins ausente"),
 ("P04 cache de regiao compartilhado entre as threads (m10)", "FaseParalela.java", "        if (!l.cacheOk || ch != l.cacheChave) {\n            l.cacheRegiao = mapa.regiaoDaSecao(sx, sz);\n            l.cacheChave = ch;\n            l.cacheOk = true;\n        }\n        return l.cacheRegiao;", "        if (ch != compChave) {\n            compRegiao = mapa.regiaoDaSecao(sx, sz);\n            compChave = ch;\n        }\n        return compRegiao;\n    }\n\n    private long compChave = Long.MIN_VALUE;\n    private int compRegiao;\n\n    private void semUso() {"),
 ("P06 pedido delegado nao suja o lote da regiao alvo", "FaseParalela.java", "long[] sujar = l == null ? null : aSujar(l, op, alvo);", "long[] sujar = null;"),
 ("P07 depois da barreira a fase das guardas continua RODANDO", "FaseParalela.java", "            Guardas.fase = Guardas.FECHADA; // juncao: em serie; o portao nao segura mais\n", ""),
 ("P08 lote ja sujo e publicado para as threads de regiao", "FaseParalela.java", "            if (l.sujo) {\n                Andamento a = new Andamento(l);", "            if (false && l.sujo) {\n                Andamento a = new Andamento(l);"),
 ("P09 thread que nao acabou no prazo, sem lote aberto, vira regiao suspeita", "FaseParalela.java", "if (!p.temLote || !(\"rodando\".equals(p.estado) || \"pedindo\".equals(p.estado))) {", "if (false) {"),
 ("P10 thread de E/S de chunks espera no portao", "FaseParalela.java", "        if (ehEsDeChunks(eu)) {\n            esDeChunks(op, eu);\n            return;\n        }\n", ""),
 ("P12 tempo do lote nao e entregue ao orcamento", "FaseParalela.java", "                    jogo.tempoDoLote(l.regiao, fe.ns);", "                    // nada"),
 ("P13 a vez do orcamento nao e fechada antes da barreira", "FaseParalela.java", "        jogo.fecharVezDoOrcamento();\n", ""),
 ("P14 a marca do vigia nao e posta antes da barreira", "FaseParalela.java", "        jogo.marcarVigia(limpos.isEmpty() ? MARCA_VAZIA : new NaBarreira(limpos.size()));\n", ""),
 ("P35 pedido sem posicao nao suja os outros lotes", "FaseParalela.java", "        if (n == 0) {\n            return null;\n        }", "        if (true) {\n            return null;\n        }"),
 ("P36 a parada nao espera os trabalhadores (prazo zero)", "FaseParalela.java", "List<Preso> presos = b.encerrar(resta);", "List<Preso> presos = b.encerrar(0L);"),
 ("P37 leitura fora do dono nunca e vista", "FaseParalela.java", "        return alvo != l.regiao;", "        return false;"),
 ("P38 erro nosso depois da barreira derruba o resultado (a violacao some)", "FaseParalela.java", "            r.invariantes = Collections.singletonList(\"a foto dos invariantes depois da barreira falhou (\" + t.getClass().getName() + \"): conta como quebrado\");\n            erroNaVolta(\"[paralelo] erro ao conferir os invariantes depois da barreira (conta como invariante quebrado)\", t);", "            throw new IllegalStateException(t);"),
 # Lote e Juncao (sem Minecraft)
 ("P15 espera de teste paga em todo tile do lote", "Lote.java", "            esperou = true; // a espera de teste da regiao", "            // esperou = true; // a espera de teste da regiao"),
 ("P16 juncao aplica os adiados de lote SEM fecho (m10)", "Juncao.java", "            Andamento.Fecho f = a.fecho();\n            if (f == null) {", "            aplicarAdiados(l, r);\n            Andamento.Fecho f = a.fecho();\n            if (f == null) {"),
 ("P17 juncao aplica adiados sem limite (m10)", "Juncao.java", "        while (l.aplicados < limite) {", "        while (true) {"),
 ("P18 juncao roda resto em serie numa fase abortada pela parada", "Juncao.java", "                    if (rodarResto) {", "                    if (true) {"),
 # adaptadores do modo paralelo
 ("P19 paralelo: os pedidos delegados nao chegam a politica", "OrdenadaJogo.java", "                c.violacoes = fr.pedidos.size();\n                c.violou = c.violacoes > 0;", "                c.violacoes = fr.pedidos.size();\n                c.violou = false;"),
 ("P20 n1 de volta: texto de terceiros sem protecao E veredito sem rede", ["Juncao.java", "OrdenadaJogo.java"], ["(erro == null ? \"\" : \" (\" + texto(erro) + \")\")", "            try {\n                return crash(c);\n            } catch (Throwable t) {\n                return new RuntimeException(\"paralelo: \" + (falha ? \"falha\" : \"violacao\") + \" na fase e a politica e parar (o motivo nao pode ser montado: \"\n                        + t.getClass().getName() + \")\");\n            }"], ["(erro == null ? \"\" : \" (\" + erro + \")\")", "            try {\n                return crash(c);\n            } catch (Throwable t) {\n                return null;\n            }"]),
 ("P22 paralelo: a fase nao e fechada no fim do tick", "OrdenadaJogo.java", "                    ParaleloJogo.fechar(); // JUNCAO (ou MONTANDO) -> FECHADA: sem isto a proxima fase nao abre", "                    // nada"),
 ("P24 o ticador do paralelo trata a thread de regiao como a do servidor", "ParaleloJogo.java", "            if (Thread.currentThread() instanceof ThreadRegiao) {\n                if (Injecao.algumNoLote()) {", "            if (false) {\n                if (Injecao.algumNoLote()) {"),
 ("P25 a regra de parada nao e aplicada no stopServer", "ParaleloJogo.java", "        List<String> suspeitas = f.parar(FaseParalela.PRAZO_DA_PARADA_NS);", "        List<String> suspeitas = new java.util.ArrayList<String>();"),
 ("P26 guarda de escrita ou de dono nunca delega na thread de regiao", "GanchosParalelo.java", "            return ParaleloJogo.guarda(op, w, x, z);", "            return false;"),
 ("P27 guarda de leitura de tile nunca delega", "GanchosParalelo.java", "            return ParaleloJogo.leitura(Guardas.Op.LER_TILE, w, x, z);", "            return false;"),
 ("P28 ponto adiado roda na hora na thread de regiao", "GanchosAdiados.java", "            return ParaleloJogo.loteParaAdiar(op, w, x, z);", "            return null;"),
 ("P29 carga de chunk ausente nao e delegada", "GanchosAdiados.java", "        return c != null ? c : Delegados.loadChunk(cps, x, z, r);", "        return c;"),
 ("P30 ouvinte de plugin roda na thread de regiao (38f)", "GanchosEventos.java", "        fp.delegar(Guardas.Op.EVENTO_BUKKIT, null, false, 0, 0, new OpCallEvent(pm, e));\n        return true;", "        return false;"),
 ("P31 EventBus.post roda na thread de regiao", "GanchosEventos.java", "            return fp != null && fp.guarda(Guardas.Op.EVENTO_FORGE, null, false, 0, 0, false) == FaseParalela.DELEGA;", "            return false;"),
 ("P32 sorteio no world.rand roda na thread de regiao", "GanchosEventos.java", "            return fp != null && fp.guarda(Guardas.Op.SORTEIO, null, false, 0, 0, false) == FaseParalela.DELEGA;", "            return false;"),
 ("P33 operacao delegada nao chama o metodo original", "Delegados.java", "            w.markTileEntityChunkModified(x, y, z, te);", "            // nada"),
 ("P34 leitura de tile delegada com x e z trocados", "Delegados.java", "            return w.getTileEntity(x, y, z);", "            return w.getTileEntity(z, y, x);"),
 ("P39 evento sincrono sem ouvinte vira pedido (para o mundo sem precisar)", "GanchosEventos.java", "        if (!ouvinte && sincrono) {\n            Guardas.contar(Guardas.Op.EVENTO_BUKKIT, Guardas.Res.SEGUE);\n            return true; // ninguem a chamar: o fireEvent nao faria nada\n        }\n", ""),
 ("P40 injetar erro nao lanca", "ParaleloJogo.java", "            throw new IllegalStateException(\"hoshie paralelo injetar erro: excecao de proposito no tile \" + onde);", "            Injecao.ultimo = \"nada\";"),
 ("P41 erro_serie nao sai do fim do laco", "GanchosParalelo.java", "            throw ParaleloJogo.erroSerie(null, \"no fim do laco em serie, antes da fase\");", "            ParaleloJogo.erroSerie(null, \"no fim do laco em serie, antes da fase\");"),
 # revisao do passo 6 (I1, I2, M1, m1)
 ("P42 o reinicio pelo script expulsa os jogadores sem chamar a regra de parada antes (I1: o vigia fica no portao)", "org/spigotmc/RestartCommand.java", "                if (hoshiestar.paralelo.Paralelo.LIGADO) hoshiestar.paralelo.GanchosParalelo.antesDeReiniciar();", "                if (false) hoshiestar.paralelo.GanchosParalelo.antesDeReiniciar();"),
 ("P43 a regra de parada do reinicio vem DEPOIS de os jogadores serem expulsos", ["org/spigotmc/RestartCommand.java"], ["                if (hoshiestar.paralelo.Paralelo.LIGADO) hoshiestar.paralelo.GanchosParalelo.antesDeReiniciar();", "                // Give the socket a chance to send the packets\n"], ["", "                if (hoshiestar.paralelo.Paralelo.LIGADO) hoshiestar.paralelo.GanchosParalelo.antesDeReiniciar();\n"]),
 ("P44 a chamada do reinicio nao aplica a regra de parada fora da thread do servidor", "GanchosParalelo.java", "            if (Thread.currentThread() != Guardas.servidor) {\n                ParaleloJogo.antesDeParar();", "            if (false) {\n                ParaleloJogo.antesDeParar();"),
 ("P45 a segunda chamada da regra de parada espera o prazo de novo", "FaseParalela.java", "            resta = limiteDaParadaNs - agora;", "            resta = prazoNs;"),
 ("P46 parada antes da primeira fase nao deixa marca: a fase abre depois (M1)", "FaseParalela.java", "        if (paradaPedida) {\n            motivo = MOTIVO_PARADA; // tambem", "        if (false) {\n            motivo = MOTIVO_PARADA; // tambem"),
 ("P47 a operacao delegada roda dentro do monitor do gerenciador de plugins (I2: operacao presa = stopServer preso)", "Barreira.java", "            p.resultado = p.op.rodar();\n        } catch (Throwable t) {\n            p.erro = t;\n        } finally {", "            if (m != null) {\n                synchronized (m) {\n                    p.resultado = p.op.rodar();\n                }\n            } else {\n                p.resultado = p.op.rodar();\n            }\n        } catch (Throwable t) {\n            p.erro = t;\n        } finally {"),
 ("P48 a parada nao lista a operacao delegada em atendimento na thread do servidor", "FaseParalela.java", "                suspeitas.add(atendendo);", "                // nada"),
 ("P49 as tres guardas que voltam cedo nao contam a thread de fora com a fase fechada (m1)", "GanchosParalelo.java", "            Diagnostico.visto(Guardas.Op.ADD_TILE); // teste", "            // nada"),
 ("P50 injetar prender dorme na thread de regiao em vez de fazer o pedido delegado", "ParaleloJogo.java", "        f.delegar(Guardas.Op.CARGA_CHUNK, te.getWorldObj(), true, te.xCoord + 640, te.zCoord, new OpPresa(ms, onde));", "        new OpPresa(ms, onde).rodar();"),
 ("P51 a segunda chamada da regra de parada, com a primeira ainda esperando, volta na hora (nao espera o resto do prazo)", "FaseParalela.java", "            resta = limiteDaParadaNs - agora;", "            resta = primeira ? limiteDaParadaNs - agora : 0L;"),
]


def rodar(cp, classe, arg, cwd, jopt=None, limite=120):
    try:
        t = subprocess.run([J21 + "java"] + (jopt or []) + ["-cp", cp, "hoshiestar.paralelo." + classe] + arg, capture_output=True, text=True, timeout=limite, cwd=cwd)
        falhas = [l.strip() for l in (t.stdout + t.stderr).splitlines() if l.strip().startswith("FALHA")]
        return t.returncode != 0, falhas
    except subprocess.TimeoutExpired:
        return True, ["travou (%d s)" % limite]


def copiar_pasta(ov, pacote):
    """Na sobreposicao, troca o atalho para a pasta do pacote (ex.: org/spigotmc) por uma copia: a classe mutada e escrita
    na copia, nunca nas classes do build. As pastas do caminho viram pastas de verdade, com atalhos para o resto."""
    partes = pacote.split("/")
    for i in range(len(partes)):
        rel = "/".join(partes[:i + 1])
        alvo = ov + "/" + rel
        if not os.path.islink(alvo):
            continue
        os.unlink(alvo)
        if i == len(partes) - 1:
            shutil.copytree(B + "/" + rel, alvo)
        else:
            os.makedirs(alvo)
            for d in os.listdir(B + "/" + rel):
                os.symlink(B + "/" + rel + "/" + d, alvo + "/" + d)


os.makedirs(OUT, exist_ok=True)
tc = OUT + "/testes"
shutil.rmtree(tc, ignore_errors=True)
os.makedirs(tc)
PURO = W + "/src/test/paralelo/java/hoshiestar/paralelo/"
fontes = [W + "/src/test/java/hoshiestar/teste/Verifica.java"] + sorted(glob.glob(W + "/src/test/paralelo/jogo/**/*.java", recursive=True)) \
    + [PURO + n for n in ("ApoioNucleo.java", "TesteFaseParalela.java", "TesteJuncao.java", "TesteParaleloBytecode.java")]
c = subprocess.run([J8 + "javac", "-nowarn", "-encoding", "UTF-8", "-source", "1.8", "-target", "1.8", "-cp", B + ":" + LIB, "-d", tc] + fontes, capture_output=True, text=True)
if c.returncode != 0:
    print(c.stderr)
    sys.exit(2)
for d, lig in (("lig", "true"), ("des", "false")):
    os.makedirs(OUT + "/" + d, exist_ok=True)
    open(OUT + "/" + d + "/hoshiestar.yml", "w").write("paralelo:\n  ligado: " + lig + "\n")
T = ["-Dhoshiestar.paralelo.teste=true"]
# do mais rapido ao mais lento; para no primeiro que reclama
TESTES = [("Fase", "TesteFaseJogo", [], "lig", None), ("Adiados", "TesteAdiadosJogo", ["true"], "lig", None),
          ("Adiados desligado", "TesteAdiadosJogo", ["false"], "des", None), ("Juncao", "TesteJuncao", [], "lig", None),
          ("FaseParalela", "TesteFaseParalela", [], "lig", T), ("Bytecode", "TesteParaleloBytecode", None, "lig", None),
          ("Paralelo", "TesteParaleloJogo", [], "lig", T)]
escaparam = 0
M = [m for m in M if m[0].startswith(FILTRO)]
for nome, arqs, velhos, novos in M:
    if isinstance(arqs, str):
        arqs, velhos, novos = [arqs], [velhos], [novos]
    if len(arqs) < len(velhos):
        arqs = arqs + [arqs[-1]] * (len(velhos) - len(arqs))
    textos, ruim = {}, None
    for arq, velho, novo in zip(arqs, velhos, novos):
        src = textos.get(arq) or open((W + "/src/main/java/" if "/" in arq else SRC) + arq).read()
        if src.count(velho) != 1:
            ruim = "%s: %d ocorrencias" % (arq, src.count(velho))
            break
        textos[arq] = src.replace(velho, novo)
    if ruim:
        print(nome, "=> NAO APLICOU (%s): o codigo mudou, atualize o defeito" % ruim)
        escaparam += 1
        continue
    ov = OUT + "/ovm"
    shutil.rmtree(ov, ignore_errors=True)
    os.makedirs(ov)
    for d in os.listdir(B):
        if d != "hoshiestar":
            os.symlink(B + "/" + d, ov + "/" + d)
    shutil.copytree(B + "/hoshiestar", ov + "/hoshiestar")
    for arq in textos:
        if "/" in arq:
            copiar_pasta(ov, os.path.dirname(arq))
    ms = OUT + "/msrc"
    shutil.rmtree(ms, ignore_errors=True)
    os.makedirs(ms)
    for arq, txt in textos.items():
        open(ms + "/" + os.path.basename(arq), "w").write(txt)
    c = subprocess.run([J8 + "javac", "-nowarn", "-encoding", "UTF-8", "-source", "1.8", "-target", "1.8", "-cp", B + ":" + LIB, "-d", ov] + [ms + "/" + os.path.basename(a) for a in textos], capture_output=True, text=True)
    if c.returncode != 0:
        print(nome, "=> NAO COMPILOU:", c.stderr[-300:])
        escaparam += 1
        continue
    cp = tc + ":" + ov + ":" + LIB
    pego = None
    for rotulo, classe, arg, pasta, jopt in TESTES:
        p, f = rodar(cp, classe, [ov, ov] if arg is None else arg, OUT + "/" + pasta, jopt)
        if p:
            pego = (rotulo, f)
            break
    if pego:
        print(nome, "=> PEGO por", pego[0], "|", (pego[1][0][:110] if pego[1] else "saida != 0"), flush=True)
    else:
        escaparam += 1
        print(nome, "=> ESCAPOU", flush=True)
print("defeitos: %d, escaparam: %d" % (len(M), escaparam))
sys.exit(0 if escaparam == 0 else 1)
