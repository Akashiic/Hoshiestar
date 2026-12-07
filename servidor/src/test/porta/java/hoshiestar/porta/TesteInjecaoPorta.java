/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 * Copyright (C) 2026 Projeto Hoshiestar
 *
 * Este programa e software livre: voce pode redistribui-lo e/ou modifica-lo sob os termos da
 * GNU General Public License publicada pela Free Software Foundation, versao 3 da Licenca ou
 * (a seu criterio) qualquer versao posterior. Distribuido SEM QUALQUER GARANTIA.
 * Veja <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package hoshiestar.porta;

import hoshiestar.teste.Verifica;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Degrau C, passo 2: as ferramentas de teste da porta sem Minecraft. Roda duas vezes (o interruptor e static final):
 * {@code ligado} (com -Dhoshiestar.porta.teste=true) e {@code desligado} (sem). Ligado: regras de gravacao (por coordenada,
 * uma vez e sempre, IOException e RuntimeException, lenta), alvos armados (consumidos uma vez, sob disputa), o comando que so
 * anota, e a coreografia das threads com uma "carga" falsa que nunca volta (a principal tem de sair no prazo; o vigia
 * interrompe a de fora). Desligado: tudo recusado e o gancho de gravacao nao conta nem lanca.
 */
public final class TesteInjecaoPorta {

    public static void main(String[] args) throws Exception {
        boolean ligado = args.length > 0 && args[0].equals("ligado");
        Verifica v = new Verifica("TesteInjecaoPorta " + (ligado ? "ligado" : "desligado"));
        try {
            v.igual(ligado, InjecaoPorta.TESTE, "a propriedade chegou a JVM");
            if (ligado) {
                gravacao(v);
                armados(v);
                comando(v);
                marca(v);
                threads(v);
            } else {
                desligado(v);
            }
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    // ---------------------------------------------------------------- desligado

    static void desligado(Verifica v) throws Exception {
        v.sim(InjecaoGravacao.adicionar(0, 1, 1, InjecaoGravacao.Falha.IO, 0, 1) != null, "adicionar regra de gravacao: recusado");
        File f = new File("mundo/region/r.0.0.mca");
        InjecaoGravacao.aoGravar(f, 1, 1);
        v.igual(0L, InjecaoPorta.contagem("gravacao.vista"), "o gancho de gravacao nao conta nada");
        v.sim(InjecaoPorta.armar("nbt", 0, 1, 1, 1) != null, "armar alvo: recusado");
        v.sim(!InjecaoPorta.dispara("nbt", 0, 1, 1), "dispara: falso");
        v.sim(InjecaoThreads.iniciar("sem_trava", null, 0, 0, 0, 0, 1000, 1, null, null) != null, "iniciar cenario de thread: recusado");
        v.igual(-1L, InjecaoThreads.passoDaPrincipal(), "passo da principal: nada");
        String[] r = ComandoInjecao.executar(new String[] {"gravar", "io", "1", "1"});
        v.sim(r.length == 1 && r[0].contains("nao existe"), "comando injetar responde que nao existe");
        v.sim(!ComandoInjecao.haPedido(), "nenhum pedido anotado");
        String[] p = ComandoPorta.executar(new String[] {"injetar", "limpar"}, null, null, null, null, null);
        v.sim(p.length == 1 && p[0].contains("nao existe"), "hoshie porta injetar: nao existe");
        v.sim(!ComandoPorta.ajuda().contains("injetar"), "a ajuda nao fala de injetar");
        for (String t : new String[] {"marcar", "ler", "descarregar"}) {
            String[] m = ComandoInjecao.executar(new String[] {t, "1", "1", "v1"});
            v.sim(m.length == 1 && m[0].contains("nao existe") && !ComandoInjecao.haPedido(), t + ": nao existe e nao anota pedido");
        }
        v.sim(InjecaoPorta.linhasDeEstado().isEmpty(), "o estado nao tem linha de injecao");
    }

    // ---------------------------------------------------------------- gravacao

    static void gravacao(Verifica v) throws Exception {
        InjecaoPorta.zerar();
        File dim0 = new File("mundo/region/r.0.0.mca");
        File dimN = new File("mundo/DIM-1/region/r.-1.0.mca");
        File modada = new File("mundo/DIM_modada_xyz/region/r.0.0.mca"); // pasta com nome de mod, so registrada se o jogo disser
        File outroRaiz = new File("mundo2/DIM-1/region/r.0.0.mca");      // mesmo nome de dimensao em OUTRO mundo do Bukkit
        v.sim(InjecaoGravacao.chave(dim0, 3, 5) == null, "pasta ainda nao registrada: sem chave (nao vira mundo 0)");
        InjecaoGravacao.registrarPasta(new File("mundo"), 0);
        InjecaoGravacao.registrarPasta(new File("mundo/DIM-1"), -1);
        InjecaoGravacao.registrarPasta(new File("mundo/DIM_modada_xyz"), 7);
        v.igual("[7, 3, 5]", Arrays.toString(InjecaoGravacao.chave(modada, 3, 5)), "pasta de mod registrada com a dimensao do provedor");
        v.sim(InjecaoGravacao.chave(outroRaiz, 0, 0) == null, "DIM-1 de outro mundo nao registrado nao casa com o do mundo");
        InjecaoGravacao.adicionar(0, InjecaoPorta.Alvo.QUALQUER, InjecaoPorta.Alvo.QUALQUER, InjecaoGravacao.Falha.IO, 0, -1);
        InjecaoGravacao.aoGravar(modada, 0, 0);
        InjecaoGravacao.aoGravar(outroRaiz, 0, 0);
        v.igual(0L, InjecaoPorta.contagem("gravacao.falha_io"), "regra do mundo 0 nao acerta mundo de mod nem pasta desconhecida");
        v.igual(1L, InjecaoPorta.contagem("gravacao.pasta_desconhecida"), "pasta desconhecida contada");
        InjecaoGravacao.adicionar(0, 3, 5, InjecaoGravacao.Falha.IO, 0, -1); // regra de UM chunk do mesmo mundo
        v.igual(1, InjecaoGravacao.removerMundoInteiro(0), "removerMundoInteiro tira so a regra do curinga e diz quantas");
        v.igual(1, InjecaoGravacao.descrever().size(), "a regra de um chunk so continua (o mundo descarregar nao a tira)");
        v.igual(0, InjecaoGravacao.removerMundoInteiro(0), "tirar de novo: zero");
        v.igual(0, InjecaoGravacao.removerMundoInteiro(5), "mundo sem regra: zero");
        InjecaoGravacao.limpar();
        v.sim(InjecaoGravacao.descrever().isEmpty(), "limpar tira o resto");
        v.igual("[0, 3, 5]", Arrays.toString(InjecaoGravacao.chave(dim0, 3, 5)), "chave do mundo 0");
        v.igual("[-1, -29, 5]", Arrays.toString(InjecaoGravacao.chave(dimN, 3, 5)), "chave do mundo -1, regiao negativa");
        v.sim(InjecaoGravacao.chave(new File("mundo/region/level.dat"), 0, 0) == null, "nome fora do padrao: sem chave");

        // io, uma vez, so o chunk (3,5) do mundo 0
        v.sim(InjecaoGravacao.adicionar(0, 3, 5, InjecaoGravacao.Falha.IO, 0, 1) == null, "regra io uma vez anotada");
        InjecaoGravacao.aoGravar(dim0, 4, 5); // outro chunk
        InjecaoGravacao.aoGravar(dimN, 3, 5); // outro mundo
        v.igual(0L, InjecaoPorta.contagem("gravacao.falha_io"), "outro chunk e outro mundo nao falham");
        boolean io = false;
        try {
            // a forma de RegionFile.write: o gancho esta dentro do try e o catch e de IOException
            try {
                InjecaoGravacao.aoGravar(dim0, 3, 5);
            } catch (IOException e) {
                io = true; // este e o catch do RegionFile (so printStackTrace)
            }
        } catch (RuntimeException e) {
            v.sim(false, "io nao pode virar RuntimeException");
        }
        v.sim(io, "a falha io cai no catch de IOException");
        InjecaoGravacao.aoGravar(dim0, 3, 5);
        v.igual(1L, InjecaoPorta.contagem("gravacao.falha_io"), "uma vez: a segunda gravacao passa");
        v.igual(6L, InjecaoPorta.contagem("gravacao.vista"), "gravacoes vistas contadas (2 do bloco de pastas + 4 daqui)");

        // runtime, sempre
        InjecaoGravacao.limpar();
        v.sim(InjecaoGravacao.adicionar(0, 3, 5, InjecaoGravacao.Falha.RUNTIME, 0, -1) == null, "regra runtime sempre");
        for (int i = 0; i < 3; i++) {
            try {
                InjecaoGravacao.aoGravar(dim0, 3, 5);
                v.sim(false, "runtime tinha de lancar");
            } catch (IOException e) {
                v.sim(false, "runtime nao pode ser IOException (nao cairia em ACL:275)");
            } catch (RuntimeException e) {
                // atravessa o catch de IOException do RegionFile
            }
        }
        v.igual(3L, InjecaoPorta.contagem("gravacao.falha_runtime"), "sempre: tres falhas");

        // dimensao inteira (curinga), sempre
        InjecaoGravacao.limpar();
        v.sim(InjecaoGravacao.adicionar(-1, InjecaoPorta.Alvo.QUALQUER, InjecaoPorta.Alvo.QUALQUER, InjecaoGravacao.Falha.IO, 0, -1) == null, "regra do mundo -1 inteiro");
        int falhou = 0;
        for (int z = 0; z < 4; z++) {
            try {
                InjecaoGravacao.aoGravar(dimN, z, z);
            } catch (IOException e) {
                falhou++;
            }
        }
        v.igual(4, falhou, "o mundo inteiro falha");
        InjecaoGravacao.aoGravar(dim0, 0, 0);
        v.igual(4L, InjecaoPorta.contagem("gravacao.falha_io") - 1L, "o mundo 0 nao falha");

        // lenta e depois falha
        InjecaoGravacao.limpar();
        v.sim(InjecaoGravacao.adicionar(0, 1, 1, InjecaoGravacao.Falha.IO, 300, 1) == null, "regra lenta (300 ms) e depois io");
        long t0 = System.nanoTime();
        boolean falhouDepois = false;
        try {
            InjecaoGravacao.aoGravar(dim0, 1, 1);
        } catch (IOException e) {
            falhouDepois = true;
        }
        long ms = (System.nanoTime() - t0) / 1000000L;
        v.sim(falhouDepois && ms >= 280, "dormiu " + ms + " ms e depois falhou");
        v.igual(1L, InjecaoPorta.contagem("gravacao.lenta"), "gravacao lenta contada");
        v.sim(InjecaoGravacao.adicionar(0, 1, 1, InjecaoGravacao.Falha.IO, InjecaoGravacao.TETO_DORMIR_MS + 1, 1) != null, "dormir acima do teto: recusado");
        v.sim(InjecaoGravacao.adicionar(0, 1, 1, InjecaoGravacao.Falha.NENHUMA, 0, 1) != null, "regra sem efeito: recusada");
        InjecaoGravacao.limpar();
        // o teto de sono e de TODAS as regras juntas (ms x vezes que restam), nao de cada uma
        v.igual(0L, InjecaoGravacao.sonoPendenteMs(), "sem regra: zero de sono pendente");
        v.sim(InjecaoGravacao.adicionar(0, 1, 1, InjecaoGravacao.Falha.NENHUMA, 20000, 2) == null, "regra 1: 40 s de sono");
        v.igual(40000L, InjecaoGravacao.sonoPendenteMs(), "40 s pendentes");
        v.sim(InjecaoGravacao.adicionar(0, 2, 2, InjecaoGravacao.Falha.NENHUMA, 20000, 2) != null, "regra 2 de 40 s: recusada (soma 80 s)");
        v.sim(InjecaoGravacao.adicionar(0, 2, 2, InjecaoGravacao.Falha.NENHUMA, 20000, 1) == null, "regra 2 de 20 s: aceita (soma 60 s)");
        v.sim(InjecaoGravacao.adicionar(0, 3, 3, InjecaoGravacao.Falha.NENHUMA, 1, 1) != null, "uma regra de 1 ms acima do teto somado: recusada");
        String recusa = InjecaoGravacao.adicionar(0, 3, 3, InjecaoGravacao.Falha.NENHUMA, 1, 1);
        v.sim(recusa != null && recusa.contains("SOMADO") && recusa.contains("60000"), "a recusa diz que e somado: " + cortar(recusa));
        InjecaoGravacao.limpar();

        // teto FIRME com varias threads anotando ao mesmo tempo (sem checar-depois-agir): 16 pedidos de 10 s, cabem so 6 em 60 s
        final int NT = 16;
        final AtomicInteger aceitas = new AtomicInteger();
        final CountDownLatch largada = new CountDownLatch(1);
        Thread[] anotadoras = new Thread[NT];
        for (int i = 0; i < NT; i++) {
            final int cxi = 10 + i;
            anotadoras[i] = new Thread(new Runnable() {
                public void run() {
                    try {
                        largada.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (InjecaoGravacao.adicionar(0, cxi, 1, InjecaoGravacao.Falha.NENHUMA, 10000, 1) == null) {
                        aceitas.incrementAndGet();
                    }
                }
            });
            anotadoras[i].start();
        }
        largada.countDown();
        for (Thread t : anotadoras) {
            t.join();
        }
        v.igual(6, aceitas.get(), "16 threads anotando juntas: aceitas so 6 (60 s)");
        v.igual(60000L, InjecaoGravacao.sonoPendenteMs(), "sono pendente exatamente no teto, nunca acima");
        InjecaoGravacao.limpar();

        // o sono JA EM VOO conta: A (1 s) foi consumida e dorme; B (3 x 19,7 s = 59,1 s) so cabe depois que A acordar
        v.sim(InjecaoGravacao.adicionar(0, 7, 7, InjecaoGravacao.Falha.NENHUMA, 1000, 1) == null, "regra A: dorme 1 s");
        final File dim0f = dim0;
        Thread dormindo = new Thread(new Runnable() {
            public void run() {
                try {
                    InjecaoGravacao.aoGravar(dim0f, 7, 7);
                } catch (IOException e) {
                    // nao falha
                }
            }
        });
        dormindo.start();
        esperarAte(v, "A estar em voo", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoGravacao.sonoEmVooMs() > 0;
            }
        });
        v.igual(0L, InjecaoGravacao.sonoPendenteMs(), "A ja foi consumida: nada pendente");
        v.igual(1000L, InjecaoGravacao.sonoEmVooMs(), "mas 1 s esta em voo");
        String recusaVoo = InjecaoGravacao.adicionar(0, 8, 8, InjecaoGravacao.Falha.NENHUMA, 19700, 3);
        v.sim(recusaVoo != null && recusaVoo.contains("em voo"), "B recusada por causa do sono em voo: " + cortar(recusaVoo));
        dormindo.join();
        v.igual(0L, InjecaoGravacao.sonoEmVooMs(), "A acordou: nada em voo");
        v.sim(InjecaoGravacao.adicionar(0, 8, 8, InjecaoGravacao.Falha.NENHUMA, 19700, 3) == null, "B aceita depois que A acordou");
        InjecaoGravacao.limpar();
    }

    // ---------------------------------------------------------------- alvos armados

    static void armados(Verifica v) throws Exception {
        InjecaoPorta.zerar();
        v.sim(InjecaoPorta.armar("nbt", 0, 7, 8, 1) == null, "armado nbt (0,7,8) uma vez");
        v.sim(!InjecaoPorta.dispara("nbt", 0, 7, 9), "outro chunk: nao dispara");
        v.sim(!InjecaoPorta.dispara("nbt", 1, 7, 8), "outro mundo: nao dispara");
        v.sim(!InjecaoPorta.dispara("outro", 0, 7, 8), "outro nome: nao dispara");
        v.sim(InjecaoPorta.armado("nbt"), "armado");
        final int N = 8;
        final AtomicInteger acertos = new AtomicInteger();
        final CountDownLatch largada = new CountDownLatch(1);
        Thread[] ts = new Thread[N];
        for (int i = 0; i < N; i++) {
            ts[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        largada.await();
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (InjecaoPorta.dispara("nbt", 0, 7, 8)) {
                        acertos.incrementAndGet();
                    }
                }
            });
            ts[i].start();
        }
        largada.countDown();
        for (Thread t : ts) {
            t.join();
        }
        v.igual(1, acertos.get(), "disputa de 8 threads: o alvo e consumido UMA vez");
        v.sim(!InjecaoPorta.armado("nbt"), "consumido: nao esta mais armado");
        v.igual(1L, InjecaoPorta.contagem("disparou.nbt"), "disparou contado");
        InjecaoPorta.armar("erro_terreno", 0, InjecaoPorta.Alvo.QUALQUER, 4, -1);
        v.sim(InjecaoPorta.dispara("erro_terreno", 0, -9, 4) && InjecaoPorta.dispara("erro_terreno", 0, 33, 4), "curinga em cx e 'sempre'");
        int[] c = InjecaoPorta.coordenadasDe("erro_terreno");
        v.igual("[0, " + InjecaoPorta.Alvo.QUALQUER + ", 4]", Arrays.toString(c), "coordenadas do alvo");
        InjecaoPorta.armar("aninhado_geracao", 0, 1, 1, 1);
        boolean tem = false;
        for (String s : InjecaoPorta.linhasDeEstado()) {
            tem |= s.contains("aninhado_geracao") && s.contains("armado, nunca disparou");
        }
        v.sim(tem, "o estado mostra 'armado, nunca disparou'");
        InjecaoPorta.desarmarTudo();
    }

    // ---------------------------------------------------------------- comando

    static void comando(Verifica v) throws Exception {
        InjecaoPorta.zerar();
        ComandoInjecao.esvaziar();
        v.sim(ComandoInjecao.executar(new String[0])[0].startsWith("injetar <tipo>"), "sem argumento: a lista");
        String r = ComandoInjecao.executar(new String[] {"gravar", "io", "10", "-3", "mundo=-1", "vezes=sempre"})[0];
        v.sim(r.contains("anotado") && r.contains("sempre"), "gravar io anotado: " + cortar(r));
        v.sim(InjecaoGravacao.descrever().size() == 1, "uma regra de gravacao");
        v.sim(ComandoInjecao.executar(new String[] {"gravar", "talvez", "1", "1"})[0].startsWith("uso"), "gravar com modo ruim: uso");
        v.sim(ComandoInjecao.executar(new String[] {"gravar", "io", "um", "1"})[0].contains("numeros"), "coordenada ruim recusada");
        v.sim(ComandoInjecao.executar(new String[] {"gravar", "io", "1", "1", "vezes=0"})[0].contains("maior que 0"), "vezes=0 recusado");
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "1", "1", "ms=500", "depois=io"})[0].contains("dorme 500 ms"), "lenta anotada");
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "1", "1"})[0].startsWith("uso"), "lenta sem ms: uso");
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "*", "*", "ms=20000", "vezes=sempre"})[0].contains("sono total"), "lenta com vezes=sempre recusada (a parada ficaria presa)");
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "1", "1", "ms=20000", "vezes=4"})[0].contains("sono total"), "lenta com 80 s de sono total recusada");
        // ja ha uma regra de 500 ms: o teto de 60 s vale para a SOMA das regras
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "1", "1", "ms=20000", "vezes=3"})[0].contains("sono total"), "lenta de 60 s com 500 ms ja anotados: recusada (soma 60,5 s)");
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "1", "1", "ms=19000", "vezes=3"})[0].contains("dorme 19000 ms"), "lenta de 57 s aceita (soma 57,5 s)");
        v.sim(ComandoInjecao.executar(new String[] {"lenta", "2", "2", "ms=3000"})[0].contains("sono total"), "mais 3 s: recusada (soma 60,5 s)");
        v.sim(ComandoInjecao.executar(new String[] {"salvar"})[0].contains("saveChunkData") && ComandoInjecao.haPedido(), "salvar anotado e enfileirado para a principal");
        ComandoInjecao.tirar();
        r = ComandoInjecao.executar(new String[] {"nbt", "2", "2"})[0];
        v.sim(r.contains("anotado") && r.contains("sempre"), "nbt armado, padrao sempre: " + cortar(r));
        v.sim(InjecaoPorta.armado("nbt"), "nbt esta armado");
        v.sim(InjecaoPorta.dispara("nbt", 0, 2, 2) && InjecaoPorta.dispara("nbt", 0, 2, 2) && InjecaoPorta.dispara("nbt", 0, 2, 2), "nbt sempre: dispara em todo salvamento");
        v.sim(InjecaoPorta.alvoCasa("nbt", 0, 2, 2) && !InjecaoPorta.alvoCasa("nbt", 0, 2, 3) && !InjecaoPorta.alvoCasa("nbt", 1, 2, 2), "alvoCasa: so o chunk e o mundo do alvo");
        r = ComandoInjecao.executar(new String[] {"nbt", "2", "2", "vezes=1"})[0];
        v.sim(r.contains("1 vez(es)"), "nbt vezes=1 explicito: " + cortar(r));
        v.sim(InjecaoPorta.dispara("nbt", 0, 2, 2) && !InjecaoPorta.dispara("nbt", 0, 2, 2), "nbt vezes=1: dispara uma vez so");
        v.sim(InjecaoPorta.alvoCasa("nbt", 0, 2, 2) && !InjecaoPorta.armado("nbt"), "consumido: nao armado, mas o alvo ainda conta os salvamentos que viu");
        ComandoInjecao.executar(new String[] {"nbt", "2", "2", "vezes=sempre"});
        r = ComandoInjecao.executar(new String[] {"aninhado", "etapa2", "5", "5"})[0];
        v.sim(r.contains("armado"), "aninhado etapa2 armado");
        v.sim(r.contains("so sai na GERACAO") && r.contains("nao da o aviso"), "o texto da etapa 2 diz que o aviso 'already being loaded' nao sai nela: " + cortar(r));
        v.sim(ComandoInjecao.haPedido(), "aninhado etapa2 enfileirou o disparo para a principal");
        ComandoInjecao.Pedido p = ComandoInjecao.tirar();
        v.sim(p != null && p.tipo.equals("carregar_etapa2") && p.cx == 5, "pedido carregar_etapa2 na fila");
        ComandoInjecao.executar(new String[] {"aninhado", "geracao", "6", "6", "disparar=nao"});
        v.sim(!ComandoInjecao.haPedido(), "disparar=nao: nao enfileira");
        ComandoInjecao.executar(new String[] {"erro", "terreno", "7", "7"});
        v.sim(!ComandoInjecao.haPedido() && InjecaoPorta.armado("erro_terreno"), "erro terreno: armado e sem disparo por padrao");
        ComandoInjecao.executar(new String[] {"erro", "populacao", "7", "7", "disparar=sim"});
        v.sim(ComandoInjecao.tirar().tipo.equals("carregar_erro_populacao"), "erro populacao com disparar=sim enfileira");
        ComandoInjecao.executar(new String[] {"duplo", "8", "8"});
        ComandoInjecao.executar(new String[] {"regenerar", "9", "9"});
        v.igual("duplo", ComandoInjecao.tirar().tipo, "duplo na fila");
        v.igual("regenerar", ComandoInjecao.tirar().tipo, "regenerar na fila");
        ComandoInjecao.executar(new String[] {"thread", "monitor_pm", "1", "2", "ms=500"});
        ComandoInjecao.Pedido t = ComandoInjecao.tirar();
        v.sim(t.tipo.equals("thread_monitor_pm") && t.numero("ms", 0) == 500, "thread monitor_pm na fila com ms");
        v.sim(ComandoInjecao.executar(new String[] {"thread", "inventada", "1", "2"})[0].startsWith("uso"), "thread inventada: uso");
        v.sim(ComandoInjecao.executar(new String[] {"excecao", "parada", "3", "3"})[0].contains("armado"), "excecao parada armada");
        v.sim(InjecaoPorta.armado("excecao_parada"), "excecao_parada armada");
        v.sim(ComandoInjecao.executar(new String[] {"excecao", "es", "3", "3"})[0].contains("Chunk I/O Executor Thread-teste"), "excecao es anotada");
        v.sim(ComandoInjecao.executar(new String[] {"excecao", "inventada", "3", "3"})[0].contains("excecao (b) e 'injetar thread monitor_pm'"), "o uso da excecao diz (b) para monitor_pm");
        v.sim(ComandoInjecao.executar(new String[] {"erro", "populacao", "3", "3"})[0].contains("CAI"), "o texto do erro de populacao diz que o servidor de teste cai");
        ComandoInjecao.tirar();
        r = ComandoInjecao.executar(new String[] {"dimensao", "0"})[0];
        v.sim(r.startsWith("uso"), "dimensao 0 recusada");
        r = ComandoInjecao.executar(new String[] {"dimensao", "7"})[0];
        v.sim(r.contains("falha com IOException") && ComandoInjecao.tirar().tipo.equals("dimensao"), "dimensao 7: regra 'sempre' do mundo inteiro e pedido na fila");
        boolean mostra = false;
        for (String s : ComandoPorta.executar(new String[] {"injetar", "nbt", "1", "1"}, null, null, null, null, null)) {
            mostra |= s.contains("contadores") && s.contains("armou.nbt");
        }
        v.sim(mostra, "hoshie porta injetar mostra os contadores");
        ComandoInjecao.executar(new String[] {"limpar"});
        v.sim(InjecaoGravacao.descrever().isEmpty() && !InjecaoPorta.armado("nbt") && !ComandoInjecao.haPedido(), "limpar tira tudo");
    }

    // ---------------------------------------------------------------- marcar, descarregar, ler

    static void marca(Verifica v) throws Exception {
        InjecaoPorta.zerar();
        ComandoInjecao.esvaziar();
        // a conta do nome e do ponto fixo
        v.igual("hoshie-marca--7-14-v1", InjecaoMarca.nome(-7, 14, "v1"), "nome da marca (cx negativo sai com dois tracos)");
        v.igual("v1", InjecaoMarca.valorDe(-7, 14, "hoshie-marca--7-14-v1"), "valor lido de volta do nome");
        v.sim(InjecaoMarca.valorDe(7, 14, "hoshie-marca--7-14-v1") == null, "outro chunk: nao e a marca dele");
        v.sim(InjecaoMarca.valorDe(1, 1, "hoshie-marca-1-14-v1") == null && InjecaoMarca.valorDe(1, 14, "hoshie-marca-1-14-v1") != null, "(1,1) e (1,14) nao se confundem");
        v.sim(InjecaoMarca.valorDe(1, 1, "Paper") == null && InjecaoMarca.valorDe(1, 1, null) == null, "item de outro nome e null");
        v.igual(-104, InjecaoMarca.x(-7), "x do ponto fixo = cx*16+8");
        v.igual(232, InjecaoMarca.z(14), "z do ponto fixo = cz*16+8");
        v.igual(250, InjecaoMarca.Y, "y fixo");
        v.sim(InjecaoMarca.valorValido("v1") && InjecaoMarca.valorValido("depois_2") && !InjecaoMarca.valorValido("V1") && !InjecaoMarca.valorValido("a-b")
                && !InjecaoMarca.valorValido("") && !InjecaoMarca.valorValido(null) && !InjecaoMarca.valorValido("x234567890123456789012345"), "valor: 1 a 24 de [a-z0-9_]");

        // o comando
        String r = ComandoInjecao.executar(new String[] {"marcar", "5", "-7", "V1", "mundo=7", "abrir=sim"})[0];
        v.sim(r.contains("anotado") && r.contains("hoshie-marca-5--7-v1") && ComandoInjecao.haPedido(), "marcar anotado (o valor sai em minusculas): " + cortar(r));
        ComandoInjecao.Pedido p = ComandoInjecao.tirar();
        v.sim(p != null && p.tipo.equals("marcar") && p.dim == 7 && p.cx == 5 && p.cz == -7 && "v1".equals(p.opc.get("valor")) && p.sim("abrir", false), "pedido marcar na fila com mundo, chunk, valor e abrir");
        v.sim(ComandoInjecao.executar(new String[] {"marcar", "1", "1"})[0].startsWith("uso"), "marcar sem valor: uso");
        v.sim(ComandoInjecao.executar(new String[] {"marcar", "1", "1", "a-b"})[0].contains("valor invalido"), "valor com traco: recusado");
        v.sim(ComandoInjecao.executar(new String[] {"marcar", "*", "*", "v1"})[0].contains("numeros inteiros"), "curinga: recusado");
        v.sim(ComandoInjecao.executar(new String[] {"ler", "1", "1", "abrir=talvez"})[0].contains("sim ou nao"), "abrir= ruim: recusado");
        v.sim(!ComandoInjecao.haPedido(), "nenhum pedido ruim foi para a fila");
        v.sim(ComandoInjecao.executar(new String[] {"ler", "3", "4", "abrir=sim"})[0].contains("anotado"), "ler anotado");
        p = ComandoInjecao.tirar();
        v.sim(p.tipo.equals("ler") && p.dim == 0 && p.cx == 3 && p.cz == 4 && p.sim("abrir", false), "pedido ler na fila");
        v.sim(ComandoInjecao.executar(new String[] {"descarregar", "3", "4", "mundo=62"})[0].contains("unloadChunksIfNotNearSpawn"), "descarregar anotado");
        p = ComandoInjecao.tirar();
        v.sim(p.tipo.equals("descarregar") && p.dim == 62, "pedido descarregar na fila");
        v.sim(ComandoInjecao.executar(new String[] {"descarregar", "3"})[0].startsWith("uso"), "descarregar sem cz: uso");
        v.sim(ComandoInjecao.uso().contains("marcar <cx> <cz> <valor>") && ComandoInjecao.uso().contains("ler <cx> <cz>") && ComandoInjecao.uso().contains("descarregar <cx> <cz>"), "a lista de uso mostra os tres");
        ComandoInjecao.executar(new String[] {"limpar"});
    }

    private static String cortar(String s) {
        return s.length() > 90 ? s.substring(0, 90) + "..." : s;
    }

    // ---------------------------------------------------------------- threads

    /** Carga falsa: devolve na hora. Guarda o nome das threads que a chamaram. */
    static final class CargaFalsa implements InjecaoThreads.Carga {
        final List<String> threads = new CopyOnWriteArrayList<String>();
        final List<Integer> xs = new CopyOnWriteArrayList<Integer>();

        @Override
        public String carregar(int dim, int cx, int cz) {
            threads.add(Thread.currentThread().getName());
            xs.add(cx);
            return "ok";
        }
    }

    /** Carga falsa que nunca volta por conta propria: so sai se a thread for interrompida. */
    static final class CargaPresa implements InjecaoThreads.Carga {
        volatile boolean interrompida;
        volatile boolean comecou;

        @Override
        public String carregar(int dim, int cx, int cz) throws Exception {
            comecou = true;
            try {
                Thread.sleep(600000L);
            } catch (InterruptedException e) {
                interrompida = true;
                throw e;
            }
            return "nunca";
        }
    }

    /** Carga falsa que demora {@code ms} (aceita interrupcao). */
    static final class CargaLenta implements InjecaoThreads.Carga {
        final long ms;
        final List<Integer> xs = new CopyOnWriteArrayList<Integer>();

        CargaLenta(long ms) {
            this.ms = ms;
        }

        @Override
        public String carregar(int dim, int cx, int cz) throws Exception {
            Thread.sleep(ms);
            xs.add(cx);
            return "ok";
        }
    }

    static void esperarAte(Verifica v, String o, long maxMs, java.util.concurrent.Callable<Boolean> cond) throws Exception {
        long fim = System.nanoTime() + maxMs * 1000000L;
        while (System.nanoTime() < fim) {
            if (cond.call()) {
                return;
            }
            Thread.sleep(5);
        }
        v.sim(false, "tempo esgotado esperando: " + o);
    }

    static void threads(final Verifica v) throws Exception {
        InjecaoPorta.zerar();
        InjecaoThreads.folgaVigiaMs = 400L;
        InjecaoThreads.tetoPorCargaMs = 100L;
        // o prazo do vigia cresce com n no laco (e tem teto absoluto); nos outros tipos e ms + folga
        v.igual(400L, InjecaoThreads.prazoVigiaMs("sem_trava", 1, 0), "prazo do vigia sem_trava = ms + folga");
        v.igual(1400L, InjecaoThreads.prazoVigiaMs("monitor", 1, 1000), "prazo do vigia monitor = ms + folga");
        v.igual(3L * 105L + 400L, InjecaoThreads.prazoVigiaMs("laco", 3, 5), "prazo do laco n=3: n x (ms + teto por carga) + folga");
        v.sim(InjecaoThreads.prazoVigiaMs("laco", 50, 5) > InjecaoThreads.prazoVigiaMs("laco", 3, 5), "o prazo do laco cresce com n");
        v.igual(InjecaoThreads.TETO_VIGIA_MS, InjecaoThreads.prazoVigiaMs("laco", 1000, 20000), "prazo do laco limitado pelo teto absoluto");

        // sem trava
        CargaFalsa f = new CargaFalsa();
        v.sim(InjecaoThreads.iniciar("sem_trava", f, 0, 1, 2, 0, 1000, 1, "Chunk I/O Executor Thread-teste-", null) == null, "sem_trava iniciado");
        esperarAte(v, "sem_trava acabar", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });
        v.sim(f.threads.size() == 1 && f.threads.get(0).startsWith("Chunk I/O Executor Thread-teste-"), "a carga rodou numa thread de fora com o prefixo da E/S de chunks: " + f.threads);
        v.sim(!f.threads.get(0).equals(Thread.currentThread().getName()), "e nao na thread do teste");

        // dois cenarios ao mesmo tempo: recusa
        CargaPresa presa = new CargaPresa();
        v.sim(InjecaoThreads.iniciar("laco", presa, 0, 0, 0, 0, 1000, 5, null, null) == null, "laco com carga presa iniciado");
        v.sim(InjecaoThreads.iniciar("sem_trava", f, 0, 0, 0, 0, 1000, 1, null, null) != null, "um cenario por vez");
        // o vigia (folga 400 ms) interrompe a thread de fora presa
        esperarAte(v, "o vigia interromper a thread presa", 5000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });
        v.sim(presa.comecou && presa.interrompida, "o vigia interrompeu a thread de fora presa na carga");
        v.igual(1L, InjecaoPorta.contagem("thread.vigia_interrompeu"), "interrupcao do vigia contada");

        // laco: n cargas seguidas em chunks vizinhos
        InjecaoThreads.limpar();
        CargaFalsa l = new CargaFalsa();
        v.sim(InjecaoThreads.iniciar("laco", l, 0, 10, 2, 5, 1000, 3, null, null) == null, "laco n=3");
        esperarAte(v, "laco acabar", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });
        v.igual("[10, 11, 12]", l.xs.toString(), "o laco pediu tres chunks vizinhos");
        v.sim(InjecaoThreads.atual().texto().indexOf("cortado pelo vigia") < 0, "laco que acabou no prazo: o estado nao diz 'cortado'");

        // laco longo cortado pelo vigia: 20 cargas de 200 ms, prazo 20 x (0 + 100) + 400 = 2400 ms < 4000 ms de trabalho
        InjecaoThreads.limpar();
        CargaLenta lenta = new CargaLenta(200);
        v.sim(InjecaoThreads.iniciar("laco", lenta, 0, 30, 2, 0, 1000, 20, null, null) == null, "laco n=20 de cargas lentas");
        esperarAte(v, "o vigia cortar o laco", 6000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });
        String estado = InjecaoThreads.atual().texto();
        v.sim(estado.matches(".*cortado pelo vigia apos [1-9][0-9]* de 20.*"), "o estado diz 'cortado pelo vigia apos k de 20': " + cortar(estado));
        v.sim(lenta.xs.size() < 20 && lenta.xs.size() >= 1, "o laco foi de fato cortado: " + lenta.xs.size() + " cargas");
        v.igual(2L, InjecaoPorta.contagem("thread.vigia_cortou_laco"), "corte do laco contado (o laco da carga presa la em cima tambem foi cortado: 0 de 5)");

        // o mesmo laco com folga proporcional a n (6 cargas de 100 ms, prazo 6 x 100 + 400 = 1000 ms > 600 ms): nao e cortado
        InjecaoThreads.limpar();
        CargaLenta rapida = new CargaLenta(100);
        v.sim(InjecaoThreads.iniciar("laco", rapida, 0, 30, 2, 0, 1000, 6, null, null) == null, "laco n=6 de cargas de 100 ms");
        esperarAte(v, "o laco n=6 acabar", 6000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });
        v.igual(6, rapida.xs.size(), "laco n=6 completo");
        v.sim(InjecaoThreads.atual().texto().indexOf("cortado pelo vigia") < 0, "e o estado nao diz 'cortado'");
        InjecaoThreads.limpar();

        // monitor: a principal (esta thread) quer o monitor que a de fora segura
        final CargaFalsa m = new CargaFalsa();
        v.sim(InjecaoThreads.iniciar("monitor", m, 0, 1, 1, 400, 1000, 1, null, null) == null, "monitor iniciado (segura 400 ms)");
        esperarAte(v, "a thread de fora segurar", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().segurando();
            }
        });
        long espera = InjecaoThreads.passoDaPrincipal();
        v.sim(espera >= 100 && espera < 3000, "a principal esperou o monitor " + espera + " ms (e saiu)");
        v.igual(-1L, InjecaoThreads.passoDaPrincipal(), "o passo da principal roda uma vez so");
        esperarAte(v, "monitor acabar", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });
        v.sim(m.threads.size() == 1, "a carga foi pedida pela thread que segurava o monitor");

        // monitor_pm com um objeto de fora
        Object pm = new Object();
        v.sim(InjecaoThreads.iniciar("monitor_pm", new CargaFalsa(), 0, 1, 1, 300, 1000, 1, null, null) != null, "monitor_pm sem o gerenciador: recusado");
        v.sim(InjecaoThreads.iniciar("monitor_pm", new CargaFalsa(), 0, 1, 1, 300, 1000, 1, null, pm) == null, "monitor_pm com o gerenciador");
        esperarAte(v, "a thread de fora segurar o pm", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().segurando();
            }
        });
        v.sim(InjecaoThreads.passoDaPrincipal() >= 100, "a principal esperou o monitor do gerenciador");
        esperarAte(v, "monitor_pm acabar", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().acabou();
            }
        });

        // trava (ReentrantLock) com prazo curto: a principal ESTOURA o prazo e volta
        v.sim(InjecaoThreads.iniciar("trava", new CargaFalsa(), 0, 1, 1, 1500, 150, 1, null, null) == null, "trava iniciada (segura 1500 ms; a principal espera 150)");
        esperarAte(v, "a thread de fora pegar a trava", 3000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return InjecaoThreads.atual().segurando();
            }
        });
        long t0 = System.nanoTime();
        long e2 = InjecaoThreads.passoDaPrincipal();
        long gasto = (System.nanoTime() - t0) / 1000000L;
        v.sim(e2 >= 140 && gasto < 1000, "tryLock estourou o prazo: esperou " + e2 + " ms (gasto " + gasto + ")");
        v.igual(1L, InjecaoPorta.contagem("thread.principal_estourou_trava"), "estouro da trava contado");
        InjecaoThreads.limpar();

        // future: a principal presa em Future.get esperando uma carga que nunca volta; sai no prazo
        CargaPresa presa2 = new CargaPresa();
        v.sim(InjecaoThreads.iniciar("future", presa2, 0, 1, 1, 0, 300, 1, null, null) == null, "future iniciado (prazo 300 ms)");
        t0 = System.nanoTime();
        long e3 = InjecaoThreads.passoDaPrincipal();
        gasto = (System.nanoTime() - t0) / 1000000L;
        v.sim(e3 >= 280 && gasto < 3000, "Future.get saiu no prazo: " + e3 + " ms");
        v.igual(1L, InjecaoPorta.contagem("thread.future_estourou"), "estouro do Future contado");
        v.sim(InjecaoThreads.atual().acabou(), "cenario future acabou");
        esperarAte(v, "a thread de fora do future ser interrompida (cancel(true))", 2000, new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return true;
            }
        });
        Thread.sleep(100);
        v.sim(presa2.interrompida, "a carga presa foi interrompida pelo cancel");
        v.igual(-1L, InjecaoThreads.passoDaPrincipal(), "depois de acabar, nada mais a fazer");
        InjecaoThreads.limpar();
    }
}
