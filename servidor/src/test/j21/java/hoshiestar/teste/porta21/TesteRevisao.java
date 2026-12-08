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
package hoshiestar.teste.porta21;

import static hoshiestar.teste.porta21.TesteNucleoPorta.checar;
import static hoshiestar.teste.porta21.TesteNucleoPorta.dormir;
import static hoshiestar.teste.porta21.TesteNucleoPorta.esperarAte;
import static hoshiestar.teste.porta21.TesteNucleoPorta.fora;
import static hoshiestar.teste.porta21.TesteNucleoPorta.params;

import hoshiestar.j21.porta.Bilhete;
import hoshiestar.j21.porta.Contador;
import hoshiestar.j21.porta.Entrada;
import hoshiestar.j21.porta.ErroAninhado;
import hoshiestar.j21.porta.Estado;
import hoshiestar.j21.porta.Executa;
import hoshiestar.j21.porta.GanchoTeste;
import hoshiestar.j21.porta.Modo;
import hoshiestar.j21.porta.Parametros;
import hoshiestar.j21.porta.PortaMundo;
import hoshiestar.j21.porta.Portas;
import hoshiestar.j21.porta.QuemEPadrao;
import hoshiestar.j21.porta.SeguraTrava;
import hoshiestar.j21.porta.TravaPorMX;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Testes da rodada 2 do passo 4 (achados da revisao de concorrencia): cada um prova uma regra que os testes da rodada 1
 * nao provavam (uma mutacao sobrevivia) ou um conserto do nucleo. Chamados por {@link TesteNucleoPorta#main}.
 */
final class TesteRevisao {

    private TesteRevisao() {
    }

    static void todos() throws Exception {
        drenoTemFim();
        orfaNaoEspera();
        semFinallyDentroDeOutroCorpo();
        semFinallyPeloCorpo();
        ordemEscritaVarredura();
        interrupcao();
        paradaDoisMundos();
        janelaDosErros();
        escritaSoPeloDono();
        objetoVelho();
        cruzadoUmaVez();
        marcaCruzadoNaoEscondeAninhado();
        entregueComErro();
        // rodada 3 (segunda revisao de concorrencia)
        voltaReleMapa();
        cruzadoOriginalAninhado();
        paradaSegundaChamada();
        publicarNaoTrocaDeOutra();
        pedidoAssincronoDeFora();
        // passo 5 (pendencia 36g)
        cancelarDistingueRunnable();
        removerMundoTiraDaLista();
    }

    /**
     * Achado 1: o dreno tem fim proprio. A principal pega o pedido de F1; dentro do gancho PEGOU, F2 enfileira um pedido
     * novo. Esse pedido chegou DURANTE o dreno: fica para o proximo ponto de dreno (drenar() devolve 1, nao 2).
     */
    static void drenoTemFim() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(1000, 60_000, 60_000, false)).euSouPrincipal();
        c.portas.fimDoPrimeiroTick();
        AtomicReference<Thread> f2 = new AtomicReference<>();
        AtomicBoolean uma = new AtomicBoolean();
        AtomicBoolean f2NaFila = new AtomicBoolean();
        c.portas.definirGancho((ponto, mundo, x, z) -> {
            if (ponto == GanchoTeste.Ponto.PEGOU && uma.compareAndSet(false, true)) {
                f2.set(fora("fora-dreno-2", () -> c.jogo.loadChunk(201, 2, null)));
                f2NaFila.set(esperarAte(() -> mundo.tamanhoFila() == 1, 3000));
            }
        });
        Thread f1 = fora("fora-dreno-1", () -> c.jogo.loadChunk(201, 1, null));
        boolean f1NaFila = esperarAte(() -> c.porta.tamanhoFila() == 1, 3000);
        int n1 = c.porta.drenar();
        int filaDepois = c.porta.tamanhoFila();
        int n2 = c.porta.drenar();
        f1.join(3000);
        if (f2.get() != null) {
            f2.get().join(3000);
        }
        String eu = Thread.currentThread().getName();
        boolean ok = f1NaFila && f2NaFila.get() && n1 == 1 && filaDepois == 1 && n2 == 1 && !f1.isAlive() && f2.get() != null
                && !f2.get().isAlive() && eu.equals(c.jogo.quemPublicou.get(JogoFalso.k(201, 1)))
                && eu.equals(c.jogo.quemPublicou.get(JogoFalso.k(201, 2))) && c.e(Executa.ENTREGUE) == 2;
        checar("dreno tem fim: o pedido que chega durante o dreno fica para o proximo ponto (drenar() devolve 1, depois 1)", ok,
                "n1=" + n1 + " fila depois=" + filaDepois + " n2=" + n2 + " " + c.porta.contadores().foto());
    }

    /**
     * Achado 4 (B2 da sonda): thread de fora, modo principal, chama originalLoadChunk direto (entrada "sem finally", pilha
     * vazia) e a geracao pede o mesmo chunk. Sem como distinguir de uma orfa, o pedido e contado como ORFA_PROVAVEL (§3.4),
     * mas NUNCA entrega nem espera (I5): carrega na propria thread. A principal aqui nunca drena; prazo de 5 s.
     */
    static void orfaNaoEspera() throws InterruptedException {
        TesteNucleoPorta.Ctx d = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(100, 5000, 60_000, false));
        d.portas.fimDoPrimeiroTick();
        Thread nunca = new Thread(() -> { }, "principal-que-nao-drena");
        d.quem.definirPrincipal(nunca);
        d.jogo.principal = nunca;
        AtomicInteger n = new AtomicInteger();
        d.jogo.dentroDaGeracao = k -> {
            if (n.getAndIncrement() == 0) {
                d.jogo.loadChunk(6, 6, null);
            }
        };
        AtomicInteger pilha = new AtomicInteger(-1);
        long t0 = System.nanoTime();
        Thread t = fora("fora-direto", () -> {
            d.jogo.originalLoadChunk(6, 6);
            pilha.set(d.porta.pilhaDaThreadAtual());
        });
        t.join(3000);
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        // a carga por originalLoadChunk direto, fora da principal, tem contador proprio (rodada 3): 1 (so a de fora; a de
        // dentro passou pelo involucro)
        boolean ok = !t.isAlive() && ms < 1000 && d.c(Contador.ENTREGUES) == 0 && d.c(Contador.ORFA_PROVAVEL) == 1
                && d.e(Executa.ORFA_PROVAVEL) == 1 && d.porta.tamanhoRegistro() == 0 && pilha.get() == 0
                && "fora-direto".equals(d.jogo.quemPublicou.get(JogoFalso.k(6, 6)))
                && d.c(Contador.ORIGINAL_DIRETO_FORA_DA_PRINCIPAL) == 1
                && d.porta.amostras().de(hoshiestar.j21.porta.Amostras.Tipo.FORA_DA_PRINCIPAL).size() == 1;
        checar("orfa provavel (aninhado verdadeiro com a pilha vazia, thread de fora, principal) nunca espera: carrega aqui", ok,
                ms + " ms, " + d.porta.contadores().foto());
    }

    /**
     * Mutacao x16: regra "contra entrada sem finally, so conta" pelo caminho de {@link PortaMundo#entrada} com a pilha NAO
     * vazia (o pedido vem de dentro de outro corpo, entao nao e orfa provavel). Orfa "sem finally" de (8,8); depois a geracao
     * de (9,9) pede (8,8). Em todo modo: so conta, nunca Error, 1 carga de cada.
     */
    static void semFinallyDentroDeOutroCorpo() {
        for (Modo modo : Modo.values()) {
            TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(modo, Parametros.padrao()).euSouPrincipal();
            c.portas.fimDoPrimeiroTick();
            c.jogo.dentroDaGeracao = k -> {
                throw new RuntimeException("gerador falhou");
            };
            try {
                c.jogo.originalLoadChunk(8, 8);
            } catch (RuntimeException engolido) {
                // o mod engole: fica a entrada "sem finally" orfa
            }
            AtomicReference<Object> rx = new AtomicReference<>();
            c.jogo.dentroDaGeracao = k -> {
                if (k == JogoFalso.k(9, 9)) {
                    rx.set(c.jogo.loadChunk(8, 8, null));
                }
            };
            boolean erro = false;
            Object ry = null;
            try {
                ry = c.jogo.loadChunk(9, 9, null);
            } catch (ErroAninhado e) {
                erro = true;
            }
            boolean ok = !erro && ry != null && rx.get() == c.jogo.mapa.get(JogoFalso.k(8, 8)) && c.jogo.publicacoes(8, 8) == 1
                    && c.jogo.publicacoes(9, 9) == 1 && c.c(Contador.ANINHADO_SEM_FINALLY) == 1 && c.c(Contador.ORFA_PROVAVEL) == 0
                    && c.c(Contador.ERRO_ANINHADO_LANCADO) == 0 && c.porta.tamanhoRegistro() == 0 && c.porta.pilhaDaThreadAtual() == 0;
            checar("pedido contra \"sem finally\" de dentro de outro corpo (" + modo + "): so conta, nunca Error", ok,
                    "erro=" + erro + " " + c.porta.contadores().foto());
        }
    }

    /**
     * Mutacao x16 pelo comeco do corpo: mod chama originalLoadChunk(X) direto e a geracao chama originalLoadChunk(X) direto
     * de novo (Galacticraft BlockVec3.getTileEntityForce). O segundo comeco de corpo acha a entrada "sem finally" da propria
     * thread: so conta, nunca Error, em todo modo (com aninhado_geracao: erro ligado).
     */
    static void semFinallyPeloCorpo() {
        for (Modo modo : Modo.values()) {
            TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(modo, Parametros.padrao()).euSouPrincipal();
            c.portas.fimDoPrimeiroTick();
            AtomicBoolean uma = new AtomicBoolean();
            c.jogo.dentroDaGeracao = k -> {
                if (uma.compareAndSet(false, true)) {
                    c.jogo.originalLoadChunk(10, 10);
                }
            };
            boolean erro = false;
            try {
                c.jogo.originalLoadChunk(10, 10);
            } catch (ErroAninhado e) {
                erro = true;
            }
            boolean ok = !erro && c.c(Contador.ANINHADO_SEM_FINALLY) == 1 && c.c(Contador.ERRO_ANINHADO_LANCADO) == 0
                    && c.c(Contador.ANINHADO) == 0 && c.porta.tamanhoRegistro() == 0;
            checar("comeco de corpo contra a propria \"sem finally\" (originalLoadChunk direto 2x, " + modo + "): so conta, nunca Error",
                    ok, "erro=" + erro + " " + c.porta.contadores().foto());
        }
    }

    /**
     * Mutacoes x1 e parada_bandeira_depois_da_varredura, deterministicas: a thread F decide entregar (leu modo e bandeira
     * velhos) e fica presa ANTES do offer (SeguraTrava falsa, A10 ligada). A parada (ou o rebaixamento) escreve o campo e
     * varre a fila (vazia); no gancho VARREU_FILA, F e solta, enfileira e rele. Como o campo ja foi escrito ANTES da
     * varredura, F ve o valor novo e se acorda sozinha: termina na hora. Se a varredura viesse antes da escrita, F leria o
     * valor velho e esperaria o prazo (60 s).
     */
    static void ordemEscritaVarredura() throws InterruptedException {
        for (int lado = 0; lado < 2; lado++) {
            boolean parada = lado == 0;
            CountDownLatch naJanela = new CountDownLatch(1);
            CountDownLatch solta = new CountDownLatch(1);
            AtomicReference<Thread> fRef = new AtomicReference<>();
            SeguraTrava falsa = new SeguraTrava() {
                @Override
                public boolean seguraMonitor() {
                    if (Thread.currentThread() == fRef.get()) {
                        naJanela.countDown();
                        try {
                            solta.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return false;
                }

                @Override
                public boolean principalPresaPor(Thread t) {
                    return false;
                }
            };
            TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(200, 60_000, 60_000, true), falsa);
            c.portas.fimDoPrimeiroTick();
            Thread nunca = new Thread(() -> { }, "principal-que-nao-drena");
            c.quem.definirPrincipal(nunca);
            c.jogo.principal = nunca;
            AtomicBoolean enfileirou = new AtomicBoolean();
            AtomicBoolean releuNoGancho = new AtomicBoolean();
            c.portas.definirGancho((ponto, mundo, x, z) -> {
                if (ponto == GanchoTeste.Ponto.ENFILEIROU) {
                    enfileirou.set(true);
                } else if (ponto == GanchoTeste.Ponto.VARREU_FILA && solta.getCount() > 0) {
                    solta.countDown();
                    Thread f = fRef.get();
                    // F enfileira e rele: ou ja terminou (se acordou), ou esta esperando no Pedido
                    releuNoGancho.set(esperarAte(() -> enfileirou.get() && (!f.isAlive() || f.getState() == Thread.State.TIMED_WAITING), 3000));
                    dormir(20);
                }
            });
            Thread f = new Thread(() -> c.jogo.loadChunk(97, 97, null), "fora-janela-2");
            f.setDaemon(true);
            fRef.set(f);
            f.start();
            boolean presa = naJanela.await(3, TimeUnit.SECONDS);
            if (parada) {
                c.portas.levantarParada();
            } else {
                c.porta.rebaixar(Modo.CONTAR, "teste da ordem");
            }
            f.join(2000);
            Executa esperado = parada ? Executa.VOLTA_PARADA : Executa.VOLTA_REBAIXOU;
            Contador acordou = parada ? Contador.ACORDADOS_PARADA : Contador.ACORDADOS_REBAIXAMENTO;
            boolean ok = presa && releuNoGancho.get() && !f.isAlive() && c.e(esperado) == 1 && c.c(acordou) == 1
                    && c.c(Contador.ENTREGUES) == 1 && c.jogo.publicacoes(97, 97) == 1 && c.porta.tamanhoFila() == 0;
            checar("ordem " + (parada ? "bandeira" : "modo") + " antes da varredura: pedido que entra logo depois da varredura se acorda sozinho",
                    ok, "presa=" + presa + " releu=" + releuNoGancho.get() + " viva=" + f.isAlive() + " " + c.porta.contadores().foto());
        }
    }

    /**
     * Mutacao x2: thread interrompida enquanto espera (pedido NA_FILA ou EM_EXECUCAO) nao desiste: segue esperando, 1 carga,
     * na principal, e a marca de interrupcao volta no fim.
     */
    static void interrupcao() throws Exception {
        for (int lado = 0; lado < 2; lado++) {
            TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(50, 60_000, 60_000, false));
            c.portas.fimDoPrimeiroTick();
            CountDownLatch dentro = new CountDownLatch(1);
            CountDownLatch solta = new CountDownLatch(1);
            c.jogo.ouvinte = k -> {
                dentro.countDown();
                try {
                    solta.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            TesteNucleoPorta.PrincipalFalsa p = new TesteNucleoPorta.PrincipalFalsa(c);
            AtomicReference<Object> r = new AtomicReference<>();
            AtomicBoolean marca = new AtomicBoolean();
            Thread t = fora("fora-interrompida", () -> {
                r.set(c.jogo.loadChunk(1, 1, null));
                marca.set(Thread.currentThread().isInterrupted());
            });
            boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 1, 2000);
            if (lado == 1) {
                p.iniciar();
                dentro.await(3, TimeUnit.SECONDS);
            }
            for (int i = 0; i < 20; i++) {
                t.interrupt();
                dormir(5);
            }
            boolean aindaEspera = t.isAlive() && c.jogo.publicacoes(1, 1) == 0;
            if (lado == 0) {
                p.iniciar();
            }
            solta.countDown();
            t.join(5000);
            boolean ok = naFila && aindaEspera && !t.isAlive() && c.jogo.publicacoes(1, 1) == 1
                    && r.get() == c.jogo.mapa.get(JogoFalso.k(1, 1)) && "principal-falsa".equals(c.jogo.quemPublicou.get(JogoFalso.k(1, 1)))
                    && marca.get() && c.e(Executa.ENTREGUE) == 1 && c.c(Contador.PRAZO_VENCIDO) == 0 && c.c(Contador.VOLTAS_PELA_GUARDA) == 0;
            checar("interrupcao durante a espera (" + (lado == 0 ? "NA_FILA" : "EM_EXECUCAO") + "): segue esperando, 1 carga na principal, marca devolvida",
                    ok, "esperava=" + aindaEspera + " marca=" + marca.get() + " " + c.porta.contadores().foto());
            p.fim();
        }
    }

    /** Mutacao x7: a parada acorda a fila de TODOS os mundos. */
    static void paradaDoisMundos() throws InterruptedException {
        QuemEPadrao quem = new QuemEPadrao();
        TesteNucleoPorta.DiarioFalso diario = new TesteNucleoPorta.DiarioFalso();
        Portas portas = new Portas(quem, new TravaPorMX(quem), new TesteNucleoPorta.RelogioFalso(), diario);
        JogoFalso.GuardaFalsa g = new JogoFalso.GuardaFalsa();
        JogoFalso ja = new JogoFalso(g);
        JogoFalso jb = new JogoFalso(g);
        Parametros par = params(100, 60_000, 60_000, false);
        PortaMundo a = portas.novoMundo("A", Modo.CORRIGIR, par, g, (x, z) -> ja.loadChunk(x, z, null));
        PortaMundo b = portas.novoMundo("B", Modo.PRINCIPAL, par, g, (x, z) -> jb.loadChunk(x, z, null));
        ja.porta = a;
        jb.porta = b;
        portas.fimDoPrimeiroTick();
        Thread nunca = new Thread(() -> { }, "principal-que-nao-drena");
        quem.definirPrincipal(nunca);
        ja.principal = nunca;
        jb.principal = nunca;
        List<Thread> ts = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int z = i;
            ts.add(fora("fa" + i, () -> ja.loadChunk(1, z, null)));
            ts.add(fora("fb" + i, () -> jb.loadChunk(1, z, null)));
        }
        boolean naFila = esperarAte(() -> a.tamanhoFila() == 3 && b.tamanhoFila() == 3, 3000);
        portas.levantarParada();
        for (Thread t : ts) {
            t.join(3000);
        }
        boolean ok = naFila && ts.stream().noneMatch(Thread::isAlive) && a.contadores().valor(Contador.ACORDADOS_PARADA) == 3
                && b.contadores().valor(Contador.ACORDADOS_PARADA) == 3 && a.contadores().executa(Executa.VOLTA_PARADA) == 3
                && b.contadores().executa(Executa.VOLTA_PARADA) == 3 && g.passagens.get() == 6;
        checar("parada acorda a fila dos DOIS mundos", ok, "A=" + a.contadores().foto() + " B=" + b.contadores().foto());
    }

    /**
     * Mutacao x10: so 3 erros do nosso codigo DENTRO de 1 minuto rebaixam. Erros em t=0, 31 s e 62 s (relogio falso): nao
     * rebaixa; mais um em 63 s (31, 62 e 63 numa janela de 32 s): rebaixa.
     */
    static void janelaDosErros() {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, Parametros.padrao()).euSouPrincipal();
        c.portas.definirGancho((ponto, m, x, z) -> {
            if (ponto == GanchoTeste.Ponto.DECIDIR && x == 71) {
                throw new IllegalStateException("erro simulado do nosso codigo");
            }
        });
        c.jogo.loadChunk(71, 0, null);
        c.relogio.deslocamento.addAndGet(TimeUnit.SECONDS.toNanos(31));
        c.jogo.loadChunk(71, 1, null);
        c.relogio.deslocamento.addAndGet(TimeUnit.SECONDS.toNanos(31));
        c.jogo.loadChunk(71, 2, null);
        boolean naoRebaixou = c.porta.modo() == Modo.PRINCIPAL && c.c(Contador.REBAIXAMENTOS) == 0 && c.c(Contador.ERRO_NOSSO) == 3;
        c.relogio.deslocamento.addAndGet(TimeUnit.SECONDS.toNanos(1));
        c.jogo.loadChunk(71, 3, null);
        boolean rebaixou = c.porta.modo() == Modo.CONTAR && c.c(Contador.REBAIXAMENTOS) == 1;
        checar("3 erros nossos espalhados por mais de 1 minuto nao rebaixam; 3 dentro de 1 minuto rebaixam", naoRebaixou && rebaixou,
                "naoRebaixou=" + naoRebaixou + " rebaixou=" + rebaixou + " " + c.porta.contadores().foto());
    }

    /**
     * Mutacao x15 (I2): so o dono escreve na entrada. A thread A esta na geracao de (5,5); outra thread chama pronto,
     * objetoMontado, vaiPublicar e fora para (5,5): a entrada de A nao muda (so conta SEM_ENTRADA).
     */
    static void escritaSoPeloDono() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.CONTAR, Parametros.padrao());
        c.portas.fimDoPrimeiroTick();
        CountDownLatch dentro = new CountDownLatch(1);
        CountDownLatch solta = new CountDownLatch(1);
        c.jogo.dentroDaGeracao = k -> {
            dentro.countDown();
            try {
                solta.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        Thread a = fora("dona-a", () -> c.jogo.loadChunk(5, 5, null));
        boolean entrou = dentro.await(3, TimeUnit.SECONDS);
        Entrada e = c.porta.entradaDe(5, 5);
        Object estranho = new Object();
        c.porta.pronto(5, 5);
        c.porta.objetoMontado(5, 5, estranho);
        c.porta.vaiPublicar(5, 5, false);
        c.porta.fora(5, 5);
        Entrada depois = c.porta.entradaDe(5, 5);
        boolean intacta = e != null && depois == e && e.estado() == Estado.CARREGANDO && e.objeto() == null
                && c.c(Contador.SEM_ENTRADA) == 2;
        solta.countDown();
        a.join(3000);
        boolean ok = entrou && intacta && !a.isAlive() && c.jogo.publicacoes(5, 5) == 1 && c.porta.tamanhoRegistro() == 0
                && c.c(Contador.SEM_ENTRADA) == 2;
        checar("so o dono escreve na entrada (pronto/objetoMontado/vaiPublicar/fora de outra thread nao mudam nada)", ok,
                "e=" + e + " depois=" + depois + " " + c.porta.contadores().foto());
    }

    /**
     * Achado 5 (H da sonda): objeto montado pelo ACL, a leitura falha depois (safeLoadChunk devolve null) e a geracao
     * comeca. Contrato: o gancho chama {@code objetoMontado(x, z, null)}; ai o aninhado na geracao (corrigir) recebe o Error,
     * nao o objeto descartado. Sem a limpeza, recebe DEVOLVER do descartado (por isso o contrato manda limpar).
     */
    static void objetoVelho() {
        for (int lado = 0; lado < 2; lado++) {
            boolean limpa = lado == 0;
            TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.CORRIGIR, Parametros.padrao()).euSouPrincipal();
            c.portas.fimDoPrimeiroTick();
            Bilhete b = c.porta.entrada(1, 1, true);
            c.porta.comecoCorpo(1, 1, null, PortaMundo.Lugar.ORIGINAL);
            Object descartado = new Object();
            c.porta.objetoMontado(1, 1, descartado);
            if (limpa) {
                c.porta.objetoMontado(1, 1, null);
            }
            Bilhete n = null;
            boolean erro = false;
            try {
                n = c.porta.entrada(1, 1, true);
            } catch (ErroAninhado e) {
                erro = true;
            }
            c.porta.saida(n);
            c.porta.saida(b);
            boolean ok = limpa ? erro : !erro && n != null && n.acao() == Bilhete.Acao.DEVOLVER && n.objeto() == descartado;
            checar(limpa ? "objetoMontado(x, z, null) limpa: aninhado na geracao depois de leitura falha recebe o Error"
                    : "sem a limpeza o aninhado recebe o objeto descartado (o contrato manda o gancho limpar)", ok,
                    "erro=" + erro + " bilhete=" + n + " registro=" + c.porta.tamanhoRegistro());
        }
    }

    /** Achado 6: um pedido cruzado conta CRUZADO uma vez (o involucro conta; o comeco do corpo do mesmo pedido nao). */
    static void cruzadoUmaVez() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.CONTAR, Parametros.padrao());
        c.portas.fimDoPrimeiroTick();
        CountDownLatch dentro = new CountDownLatch(1);
        CountDownLatch solta = new CountDownLatch(1);
        c.jogo.dentroDaGeracao = k -> {
            if (Thread.currentThread().getName().equals("dona")) {
                dentro.countDown();
                try {
                    solta.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Thread dona = fora("dona", () -> c.jogo.loadChunk(3, 3, null));
        boolean entrou = dentro.await(3, TimeUnit.SECONDS);
        c.jogo.loadChunk(3, 3, null);                     // esta thread cruza (entrada + comeco do corpo)
        c.jogo.cwLoadChunk(3, 3);                         // e de novo pelo CW: ja esta no mapa, nao passa pela porta
        int pilha = c.porta.pilhaDaThreadAtual();
        solta.countDown();
        dona.join(3000);
        boolean ok = entrou && c.c(Contador.CRUZADO) == 1 && pilha == 0 && c.porta.tamanhoRegistro() == 0
                && c.porta.amostras().de(hoshiestar.j21.porta.Amostras.Tipo.CRUZADO).size() == 1;
        checar("um pedido cruzado conta CRUZADO uma vez (e a marca sai da pilha na saida)", ok,
                "pilha=" + pilha + " " + c.porta.contadores().foto());
    }

    /**
     * A marca de cruzado e de outro tipo que a de aninhado: com ela na pilha, um aninhado verdadeiro do mesmo chunk no
     * corrigir ainda recebe a acao (Error na geracao). Montagem pela API: entrada cruzada (marca); a outra carga acaba;
     * o corpo deste pedido cria a entrada; um pedido aninhado direto pelo comeco do corpo tem de lancar.
     */
    static void marcaCruzadoNaoEscondeAninhado() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.CORRIGIR, Parametros.padrao()).euSouPrincipal();
        c.portas.fimDoPrimeiroTick();
        CountDownLatch dentro = new CountDownLatch(1);
        CountDownLatch solta = new CountDownLatch(1);
        c.jogo.dentroDaGeracao = k -> {
            if (Thread.currentThread().getName().startsWith(QuemEPadrao.PREFIXO_ES)) {
                dentro.countDown();
                try {
                    solta.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new RuntimeException("a carga da E/S falhou");
            }
        };
        Thread es = fora(QuemEPadrao.PREFIXO_ES + "-9", () -> {
            try {
                c.jogo.loadChunk(4, 4, null);
            } catch (RuntimeException engolido) {
                // a E/S engole; o finally do involucro dela tira a entrada
            }
        });
        boolean entrou = dentro.await(3, TimeUnit.SECONDS);
        Bilhete b = c.porta.entrada(4, 4, true);           // cruzado: marca de cruzado na pilha desta thread
        solta.countDown();
        es.join(3000);
        boolean livre = c.porta.entradaDe(4, 4) == null;
        Bilhete corpo = c.porta.comecoCorpo(4, 4, null, PortaMundo.Lugar.CW);   // agora sem dono: cria "carregando" com finally
        boolean erro = false;
        try {
            c.porta.comecoCorpo(4, 4, null, PortaMundo.Lugar.ORIGINAL);         // aninhado verdadeiro, na geracao
        } catch (ErroAninhado e) {
            erro = true;
        }
        c.porta.saida(corpo);
        c.porta.saida(b);
        boolean ok = entrou && livre && b.temEntrada() && corpo.temEntrada() && erro && c.c(Contador.CRUZADO) == 1
                && c.c(Contador.ERRO_ANINHADO_LANCADO) == 1 && c.porta.tamanhoRegistro() == 0 && c.porta.pilhaDaThreadAtual() == 0;
        checar("marca de cruzado nao esconde aninhado verdadeiro (corrigir: Error)", ok,
                "livre=" + livre + " erro=" + erro + " " + c.porta.contadores().foto());
    }

    /** Achado 6: Executa.ENTREGUE conta toda carga entregue que a principal executou, inclusive a que lancou. */
    static void entregueComErro() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(1000, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        c.jogo.dentroDaGeracao = k -> {
            if (k == JogoFalso.k(202, 1)) {
                throw new IllegalStateException("gerador falhou na principal");
            }
        };
        TesteNucleoPorta.PrincipalFalsa p = new TesteNucleoPorta.PrincipalFalsa(c).iniciar();
        AtomicReference<Throwable> visto = new AtomicReference<>();
        Thread t = fora("fora-erro", () -> {
            try {
                c.jogo.loadChunk(202, 1, null);
            } catch (IllegalStateException e) {
                visto.set(e);
            }
            c.jogo.loadChunk(202, 2, null);
        });
        t.join(5000);
        p.fim();
        boolean ok = !t.isAlive() && visto.get() != null && c.e(Executa.ENTREGUE) == 2 && c.c(Contador.ENTREGUES) == 2
                && c.c(Contador.ERRO_NA_CARGA_DRENADA) == 1 && c.jogo.publicacoes(202, 2) == 1;
        checar("Executa.ENTREGUE conta tambem a carga drenada que lancou (o erro volta a quem pediu)", ok,
                "visto=" + visto.get() + " " + c.porta.contadores().foto());
    }

    // ============================================================================================ rodada 3

    /** Principal falsa que so roda o que lhe mandam (nunca drena): o pedido de fora so sai da fila por prazo, parada etc. */
    static final class PrincipalTarefas {
        final LinkedBlockingQueue<Runnable> tarefas = new LinkedBlockingQueue<>();
        final Thread t;
        volatile boolean parar;

        PrincipalTarefas(TesteNucleoPorta.Ctx c, String nome) {
            t = new Thread(() -> {
                while (!parar) {
                    try {
                        Runnable r = tarefas.poll(20, TimeUnit.MILLISECONDS);
                        if (r != null) {
                            r.run();
                        }
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, nome);
            t.setDaemon(true);
            c.quem.definirPrincipal(t);
            c.jogo.principal = t;
            t.start();
        }

        /** Roda {@code r} na principal e espera acabar (ate 5 s). */
        void rodarEEsperar(Runnable r) {
            CountDownLatch feito = new CountDownLatch(1);
            tarefas.add(() -> {
                try {
                    r.run();
                } finally {
                    feito.countDown();
                }
            });
            try {
                feito.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Achado importante da rodada 2 (sonda V1): a volta (prazo, parada, rebaixamento, A10) relê o mapa. A thread F pede X e
     * entra na fila (ou, na A10, vai direto a guarda). No gancho VAI_VOLTAR (F ja desistiu e vai passar pela guarda), a
     * principal carrega X por conta propria, por inteiro, e escreve um bloco nele (jogador chegando). F tem de receber o
     * objeto da principal: 1 publicacao, o bloco continua no mapa. Sem relogio: a ordem e forcada pelo gancho. Nos dois
     * involucros (CPS.loadChunk com o chunk no disco e na geracao; CW.loadChunk).
     */
    static void voltaReleMapa() throws InterruptedException {
        String[] motivos = {"prazo", "parada", "rebaixamento", "A10"};
        String[] caminhos = {"CPS, chunk no disco", "CPS, geracao", "CW"};
        for (String motivo : motivos) {
            for (int caminho = 0; caminho < caminhos.length; caminho++) {
                voltaReleMapa(motivo, caminho, caminhos[caminho]);
            }
        }
    }

    private static void voltaReleMapa(String motivo, int caminho, String nomeCaminho) throws InterruptedException {
        boolean a10 = motivo.equals("A10");
        long prazo = motivo.equals("prazo") ? 30 : 60_000;
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(5000, prazo, 60_000, a10));
        c.portas.fimDoPrimeiroTick();
        PrincipalTarefas p = new PrincipalTarefas(c, "principal-volta");
        int x = 310 + caminho;
        int z = 7;
        long k = JogoFalso.k(x, z);
        if (caminho == 0) {
            c.jogo.disco.add(k);
        }
        AtomicReference<JogoFalso.Chunk> daPrincipal = new AtomicReference<>();
        c.portas.definirGancho((ponto, mundo, gx, gz) -> {
            if (ponto == GanchoTeste.Ponto.VAI_VOLTAR && gx == x && gz == z) {
                p.rodarEEsperar(() -> {
                    JogoFalso.Chunk ch = c.jogo.loadChunk(x, z, null);      // a principal carrega X por conta propria
                    ch.blocos.add("bau com itens");
                    daPrincipal.set(ch);
                });
            }
        });
        Object mon = new Object();                                         // A10: F segura um monitor de plugin
        c.jogo.permitir(mon);
        AtomicReference<JogoFalso.Chunk> deF = new AtomicReference<>();
        Runnable pede = () -> deF.set(caminho == 2 ? c.jogo.cwLoadChunk(x, z) : c.jogo.loadChunk(x, z, null));
        Thread f = fora("fora-volta", () -> {
            if (a10) {
                synchronized (mon) {
                    pede.run();
                }
            } else {
                pede.run();
            }
        });
        boolean naFila = true;
        if (motivo.equals("parada") || motivo.equals("rebaixamento")) {
            naFila = esperarAte(() -> c.porta.tamanhoFila() == 1, 3000);
            if (motivo.equals("parada")) {
                c.portas.levantarParada();
            } else {
                c.porta.rebaixar(Modo.CONTAR, "teste da volta");
            }
        }
        f.join(5000);
        JogoFalso.Chunk noMapa = c.jogo.mapa.get(k);
        Executa esperado = switch (motivo) {
            case "prazo" -> Executa.VOLTA_PRAZO;
            case "parada" -> Executa.VOLTA_PARADA;
            case "rebaixamento" -> Executa.VOLTA_REBAIXOU;
            default -> Executa.TRAVA;
        };
        boolean ok = naFila && !f.isAlive() && daPrincipal.get() != null && noMapa == daPrincipal.get() && deF.get() == noMapa
                && noMapa.blocos.contains("bau com itens") && c.jogo.publicacoes(x, z) == 1 && c.e(esperado) == 1
                && c.guarda.passagens.get() == 1 && c.porta.tamanhoRegistro() == 0 && c.c(Contador.CRUZADO) == 0
                && c.c(Contador.PUBLICACAO_POR_CIMA) == 0;
        checar("volta por " + motivo + " rele o mapa (" + nomeCaminho + "): o chunk que a principal carregou durante a espera nao e"
                + " carregado de novo por cima", ok, "naFila=" + naFila + " publicacoes=" + c.jogo.publicacoes(x, z)
                + " objetoDaPrincipalNoMapa=" + (noMapa != null && noMapa == daPrincipal.get()) + " FRecebeuOdoMapa="
                + (deF.get() != null && deF.get() == noMapa) + " " + c.porta.contadores().foto());
        p.parar = true;
    }

    /**
     * Rodada 2, menor (sonda V2): marca de cruzado + corpo em originalLoadChunk. A carga cruzada (thread de E/S) acaba antes
     * do comeco do corpo deste pedido; o corpo ORIGINAL cria a entrada presa a marca (o finally e o do involucro); um
     * aninhado verdadeiro na geracao, pelo involucro, tem de ser visto como aninhado (corrigir: Error; contar/principal:
     * ANINHADO), nunca como orfa provavel. Depois das saidas, registro e pilha vazios.
     */
    static void cruzadoOriginalAninhado() throws InterruptedException {
        for (Modo modo : Modo.values()) {
            TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(modo, Parametros.padrao()).euSouPrincipal();
            c.portas.fimDoPrimeiroTick();
            CountDownLatch dentro = new CountDownLatch(1);
            CountDownLatch solta = new CountDownLatch(1);
            c.jogo.dentroDaGeracao = k -> {
                if (Thread.currentThread().getName().startsWith(QuemEPadrao.PREFIXO_ES)) {
                    dentro.countDown();
                    try {
                        solta.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    throw new RuntimeException("a carga da E/S falhou");
                }
            };
            Thread es = fora(QuemEPadrao.PREFIXO_ES + "-12", () -> {
                try {
                    c.jogo.loadChunk(4, 4, null);
                } catch (RuntimeException engolido) {
                    // a E/S engole; o finally do involucro dela tira a entrada
                }
            });
            boolean entrou = dentro.await(3, TimeUnit.SECONDS);
            Bilhete b = c.porta.entrada(4, 4, true);                        // cruzado: marca de cruzado na pilha
            solta.countDown();
            es.join(3000);
            boolean livre = c.porta.entradaDe(4, 4) == null;
            Bilhete corpo = c.porta.comecoCorpo(4, 4, null, PortaMundo.Lugar.ORIGINAL);   // CPS.loadChunk -> originalLoadChunk
            Entrada criada = c.porta.entradaDe(4, 4);
            boolean erro = false;
            Bilhete n = null;
            try {
                n = c.porta.entrada(4, 4, true);                            // aninhado verdadeiro, na geracao, pelo involucro
            } catch (ErroAninhado e) {
                erro = true;
            }
            c.porta.saida(n);
            c.porta.saida(corpo);
            c.porta.saida(b);
            boolean acao = modo == Modo.CORRIGIR ? erro && c.c(Contador.ERRO_ANINHADO_LANCADO) == 1
                    : !erro && n != null && n.motivo() == Executa.ANINHADO && c.c(Contador.ANINHADO) == 1;
            boolean ok = entrou && livre && criada != null && !corpo.temEntrada() && acao && c.c(Contador.ORFA_PROVAVEL) == 0
                    && c.c(Contador.ANINHADO_SEM_FINALLY) == 0 && c.c(Contador.CRUZADO) == 1 && c.c(Contador.ANOMALIA_ORDEM) == 0
                    && c.porta.tamanhoRegistro() == 0 && c.porta.pilhaDaThreadAtual() == 0;
            checar("marca de cruzado + corpo ORIGINAL (" + modo + "): o aninhado verdadeiro na geracao e aninhado, nao orfa; a saida"
                    + " da marca tira a entrada do corpo", ok, "livre=" + livre + " criada=" + criada + " erro=" + erro + " bilhete="
                    + (n == null ? null : n.acao() + "/" + n.motivo()) + " registro=" + c.porta.tamanhoRegistro() + " pilha="
                    + c.porta.pilhaDaThreadAtual() + " " + c.porta.contadores().foto());
        }
    }

    /**
     * Rodada 2, menor (sonda V3): uma segunda chamada de levantarParada so volta depois de varrer TODAS as filas. A
     * primeira (vigia de reinicio) fica presa no gancho logo depois de varrer o mundo A; a segunda (stopServer) tem de
     * acordar a thread que espera no mundo B antes de voltar. O gancho prende so a primeira thread.
     */
    static void paradaSegundaChamada() throws InterruptedException {
        QuemEPadrao quem = new QuemEPadrao();
        Portas portas = new Portas(quem, new TravaPorMX(quem), new TesteNucleoPorta.RelogioFalso(), new TesteNucleoPorta.DiarioFalso());
        JogoFalso.GuardaFalsa g = new JogoFalso.GuardaFalsa();
        JogoFalso ja = new JogoFalso(g);
        JogoFalso jb = new JogoFalso(g);
        Parametros par = params(5000, 60_000, 60_000, false);
        PortaMundo a = portas.novoMundo("A", Modo.PRINCIPAL, par, g, (x, z) -> ja.loadChunk(x, z, null));
        PortaMundo b = portas.novoMundo("B", Modo.PRINCIPAL, par, g, (x, z) -> jb.loadChunk(x, z, null));
        ja.porta = a;
        jb.porta = b;
        portas.fimDoPrimeiroTick();
        Thread nunca = new Thread(() -> { }, "principal-que-nao-drena");
        quem.definirPrincipal(nunca);
        ja.principal = nunca;
        jb.principal = nunca;
        Thread fb = fora("fora-B", () -> jb.loadChunk(1, 1, null));
        boolean naFila = esperarAte(() -> b.tamanhoFila() == 1, 3000);
        CountDownLatch noMeio = new CountDownLatch(1);
        CountDownLatch solta = new CountDownLatch(1);
        AtomicBoolean primeira = new AtomicBoolean();
        portas.definirGancho((ponto, mundo, x, z) -> {
            if (ponto == GanchoTeste.Ponto.VARREU_FILA && mundo == a && primeira.compareAndSet(false, true)) {
                noMeio.countDown();
                try {
                    solta.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        Thread w = fora("vigia-reinicio", portas::levantarParada);
        boolean presa = noMeio.await(3, TimeUnit.SECONDS);
        portas.levantarParada();                                          // stopServer: so volta depois de varrer A e B
        long acordadosB = b.contadores().valor(Contador.ACORDADOS_PARADA);
        solta.countDown();
        w.join(3000);
        fb.join(3000);
        boolean ok = naFila && presa && acordadosB == 1 && !fb.isAlive() && b.contadores().executa(Executa.VOLTA_PARADA) == 1
                && b.contadores().valor(Contador.ACORDADOS_PARADA) == 1 && jb.publicacoes(1, 1) == 1;
        checar("levantarParada (2a chamada) so volta depois de TODAS as filas varridas (sem o atalho \"ja levantada\")", ok,
                "naFila=" + naFila + " primeiraPresa=" + presa + " acordados em B quando a 2a voltou=" + acordadosB + " "
                + b.contadores().foto());
    }

    /**
     * Rodada 2, menor (mutacao y11): o registro nao troca a entrada de OUTRA thread que ainda esta nele (aqui PRONTO: ja
     * publicou, a saida ainda nao rodou). Outra thread (excecao (a), executa ela mesma) pede o mesmo chunk pelo comeco do
     * corpo (sem involucro) e depois pelo involucro: e cruzado (conta), e a entrada da primeira fica intacta.
     */
    static void publicarNaoTrocaDeOutra() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, Parametros.padrao()).euSouPrincipal();
        c.portas.fimDoPrimeiroTick();
        Bilhete b1 = c.porta.entrada(9, 9, true);                       // principal: "pedido"
        c.porta.comecoCorpo(9, 9, null, PortaMundo.Lugar.ORIGINAL);      // "carregando"
        c.porta.pronto(9, 9);                                            // "pronto", ainda no registro (com finally)
        Entrada minha = c.porta.entradaDe(9, 9);
        AtomicReference<Entrada> depoisCorpo = new AtomicReference<>();
        AtomicReference<Entrada> depoisEntrada = new AtomicReference<>();
        AtomicReference<Entrada> depoisCorpo2 = new AtomicReference<>();
        AtomicReference<Long> cruzadosNoCorpo = new AtomicReference<>();
        Thread es = fora(QuemEPadrao.PREFIXO_ES + "-11", () -> {
            Bilhete corpo0 = c.porta.comecoCorpo(9, 9, new Object(), PortaMundo.Lugar.ETAPA2);   // callStage2 sem involucro
            depoisCorpo.set(c.porta.entradaDe(9, 9));
            cruzadosNoCorpo.set(c.c(Contador.CRUZADO));
            c.porta.saida(corpo0);
            Bilhete b = c.porta.entrada(9, 9, true);                     // pelo involucro
            depoisEntrada.set(c.porta.entradaDe(9, 9));
            Bilhete corpo = c.porta.comecoCorpo(9, 9, new Object(), PortaMundo.Lugar.ETAPA2);
            depoisCorpo2.set(c.porta.entradaDe(9, 9));
            c.porta.saida(corpo);
            c.porta.saida(b);
        });
        es.join(3000);
        boolean intacta = minha != null && minha.estado() == Estado.PRONTO && depoisCorpo.get() == minha && depoisEntrada.get() == minha
                && depoisCorpo2.get() == minha && c.porta.entradaDe(9, 9) == minha;
        c.porta.saida(b1);
        boolean ok = !es.isAlive() && intacta && cruzadosNoCorpo.get() != null && cruzadosNoCorpo.get() == 1 && c.c(Contador.CRUZADO) == 2
                && c.porta.tamanhoRegistro() == 0;
        checar("o registro nao troca a entrada de outra thread (pronto, ainda no registro): cruzado pelo corpo e pelo involucro", ok,
                "intacta=" + intacta + " cruzados=" + c.c(Contador.CRUZADO) + " registro=" + c.porta.tamanhoRegistro());
    }

    /**
     * Rodada 2, menor: cancelar so larga pedido ASSINCRONO (como dropQueuedChunkLoad); pedido sincrono nunca e cancelado.
     * E o pedido assincrono de thread de fora (chunk no disco, com runnable) no modo principal: e entregue, a principal
     * carrega, quem pediu recebe o objeto do mapa.
     */
    static void pedidoAssincronoDeFora() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(5000, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        PrincipalTarefas p = new PrincipalTarefas(c, "principal-assinc");
        c.jogo.disco.add(JogoFalso.k(320, 1));
        c.jogo.disco.add(JogoFalso.k(320, 2));
        c.jogo.disco.add(JogoFalso.k(320, 3));
        AtomicReference<JogoFalso.Chunk> sinc = new AtomicReference<>();
        AtomicReference<JogoFalso.Chunk> assinc = new AtomicReference<>();
        AtomicReference<String> cancelado = new AtomicReference<>();
        Thread ts = fora("fora-sinc", () -> sinc.set(c.jogo.loadChunk(320, 1, null)));
        Thread ta = fora("fora-assinc", () -> assinc.set(c.jogo.loadChunk(320, 2, () -> { })));
        Thread tc = fora("fora-assinc-cancela", () -> cancelado.set(String.valueOf(c.jogo.loadChunk(320, 3, () -> { }))));
        boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 3, 3000);
        int cancSinc = c.porta.cancelar(320, 1);                          // sincrono: nao cancela
        int cancAssinc = c.porta.cancelar(320, 3);                        // assincrono: cancela
        tc.join(3000);
        p.rodarEEsperar(c.porta::drenar);
        ts.join(3000);
        ta.join(3000);
        boolean ok = naFila && cancSinc == 0 && cancAssinc == 1 && "null".equals(cancelado.get()) && !ts.isAlive() && !ta.isAlive()
                && sinc.get() != null && sinc.get() == c.jogo.mapa.get(JogoFalso.k(320, 1))
                && assinc.get() != null && assinc.get() == c.jogo.mapa.get(JogoFalso.k(320, 2))
                && c.jogo.publicacoes(320, 1) == 1 && c.jogo.publicacoes(320, 2) == 1 && c.jogo.publicacoes(320, 3) == 0
                && "principal-assinc".equals(c.jogo.quemPublicou.get(JogoFalso.k(320, 2)))
                && c.e(Executa.CANCELADO) == 1 && c.c(Contador.CANCELADOS) == 1 && c.e(Executa.ENTREGUE) == 2;
        checar("cancelar so larga pedido assincrono (o sincrono segue e e carregado); pedido assincrono de fora e entregue", ok,
                "naFila=" + naFila + " cancelar(sinc)=" + cancSinc + " cancelar(assinc)=" + cancAssinc + " " + c.porta.contadores().foto());
        p.parar = true;
    }

    /**
     * Passo 5, pendencia 36g: {@code cancelar(x, z, runnable)} larga so o pedido cujo Runnable e esse mesmo objeto (como
     * {@code dropQueuedChunkLoad(world, x, z, runnable)}); outro pedido da mesma coordenada, de outra thread e com outro
     * Runnable, fica na fila. {@code cancelar(x, z)} (Runnable null) so casa com pedido sem Runnable.
     */
    static void cancelarDistingueRunnable() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(5000, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        Object r1 = new Object();
        Object r2 = new Object();
        AtomicReference<Bilhete> b1 = new AtomicReference<>();
        AtomicReference<Bilhete> b2 = new AtomicReference<>();
        Thread t1 = fora("fora-r1", () -> b1.set(c.porta.entrada(330, 1, false, r1)));
        Thread t2 = fora("fora-r2", () -> b2.set(c.porta.entrada(330, 1, false, r2)));
        boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 2, 3000);
        int outro = c.porta.cancelar(330, 1, new Object());   // Runnable que ninguem pediu
        int nulo = c.porta.cancelar(330, 1);                  // Runnable null: so pedido sem Runnable
        int coordErrada = c.porta.cancelar(330, 2, r2);       // coordenada errada
        boolean intactos = c.porta.tamanhoFila() == 2 && b1.get() == null && b2.get() == null;
        int so2 = c.porta.cancelar(330, 1, r2);
        t2.join(3000);
        boolean r2Cancelado = !t2.isAlive() && b2.get() != null && b2.get().acao() == Bilhete.Acao.CANCELADO;
        boolean r1Ficou = t1.isAlive() && b1.get() == null && c.porta.tamanhoFila() == 1;
        int so1 = c.porta.cancelar(330, 1, r1);
        t1.join(3000);
        boolean ok = naFila && outro == 0 && nulo == 0 && coordErrada == 0 && intactos && so2 == 1 && r2Cancelado && r1Ficou && so1 == 1
                && !t1.isAlive() && b1.get() != null && b1.get().acao() == Bilhete.Acao.CANCELADO
                && c.c(Contador.CANCELADOS) == 2 && c.porta.tamanhoFila() == 0;
        checar("cancelar(x, z, runnable) larga so o pedido assincrono com esse Runnable (identidade); outro Runnable, null e coordenada errada nao cancelam", ok,
                "outro=" + outro + " nulo=" + nulo + " coordErrada=" + coordErrada + " so2=" + so2 + " r1Ficou=" + r1Ficou + " so1=" + so1 + " " + c.porta.contadores().foto());
    }

    /**
     * Passo 5, pendencia 36g: {@code Portas.removerMundo} tira o mundo da lista (descarga de dimensao), duas vezes nao tira de
     * novo, e acorda o pedido que esperava nele (volta pela guarda do B, relendo o mapa). 2000 mundos criados e descarregados
     * deixam a lista como estava (a lista nao so cresce).
     */
    static void removerMundoTiraDaLista() throws InterruptedException {
        TesteNucleoPorta.Ctx c = new TesteNucleoPorta.Ctx(Modo.PRINCIPAL, params(5000, 60_000, 60_000, false));
        c.portas.fimDoPrimeiroTick();
        PortaMundo extra = c.portas.novoMundo("extra", Modo.CONTAR, params(5000, 60_000, 60_000, false), () -> { }, (x, z) -> null);
        boolean dois = c.portas.mundos().size() == 2;
        AtomicReference<Bilhete> b = new AtomicReference<>();
        Thread t = fora("fora-espera-mundo", () -> b.set(c.porta.entrada(340, 1, true, null)));
        boolean naFila = esperarAte(() -> c.porta.tamanhoFila() == 1, 3000);
        boolean tirou = c.portas.removerMundo(c.porta);
        t.join(3000);
        boolean acordou = !t.isAlive() && b.get() != null && b.get().acao() == Bilhete.Acao.EXECUTAR && b.get().releiaMapa()
                && c.e(Executa.VOLTA_REBAIXOU) == 1 && c.guarda.passagens.get() == 1;
        c.porta.saida(b.get());
        boolean umaVez = !c.portas.removerMundo(c.porta) && c.portas.mundos().size() == 1 && c.portas.mundos().get(0) == extra;
        for (int i = 0; i < 2000; i++) {
            PortaMundo m = c.portas.novoMundo("d" + i, Modo.CONTAR, params(5000, 60_000, 60_000, false), () -> { }, (x, z) -> null);
            c.portas.removerMundo(m);
        }
        boolean naoCresce = c.portas.mundos().size() == 1;
        checar("Portas.removerMundo: tira o mundo, so uma vez, acorda quem esperava (releia o mapa) e a lista nao cresce com 2000 descargas",
                dois && naFila && tirou && acordou && umaVez && naoCresce,
                "dois=" + dois + " naFila=" + naFila + " tirou=" + tirou + " acordou=" + acordou + " umaVez=" + umaVez + " naoCresce=" + naoCresce);
    }
}
