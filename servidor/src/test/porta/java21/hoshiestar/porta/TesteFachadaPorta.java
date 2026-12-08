/*
 * Hoshiestar: servidor hibrido Forge + Bukkit para Minecraft 1.7.10, fork do Crucible.
 */
package hoshiestar.porta;

import hoshiestar.config.HoshiestarConfig;
import hoshiestar.embutidos.Correcoes;
import hoshiestar.j21.porta.PontePortaImpl;
import hoshiestar.j21.porta.PortaMundo;
import hoshiestar.ponte21.JogoPorta;
import hoshiestar.ponte21.PortaPonte;
import hoshiestar.ponte21.Ticket;
import hoshiestar.teste.Verifica;

import java.io.File;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Degrau C, passo 5 (rodada 2): a FACHADA REAL ({@link GanchosPorta} + {@code PontePortaImpl} + nucleo real, sem Minecraft) com o
 * mundo em modo {@code principal} (o modo dormente: so a traducao Bilhete -> Ticket o exercita) e em modo contar. Cobre o que os
 * testes com porta falsa nao provam:
 * <ul>
 * <li>A1/A3: a traducao Bilhete -> Ticket (regra I14: a volta pelo prazo sai com {@code releia}; ENTREGUE leva o objeto da principal);</li>
 * <li>A2: o erro do JOGO que a carga drenada lancou na principal chega a quem pediu (nao e engolido como erro nosso);</li>
 * <li>C1/C2: a identidade de thread do adaptador (thread de E/S e quem segura o monitor do gerenciador de plugins nao entregam);</li>
 * <li>B1/B2/B3: mundo que descarrega (contadores finais no log; gancho atrasado nao recria o mundo; a lista nao cresce);</li>
 * <li>D1/D2: corrida de criacao do mundo.</li>
 * </ul>
 * {@code TesteFachadaPorta <pasta de trabalho>} (a pasta recebe o hoshiestar.yml).
 */
public final class TesteFachadaPorta {

    static Verifica v;

    static final class Jogo implements JogoPorta {
        volatile Thread principal = Thread.currentThread();
        volatile RuntimeException lancar;
        volatile Object devolver;
        volatile Object gerenciador;
        final List<String> avisos = new CopyOnWriteArrayList<String>();

        public Thread threadPrincipal() { return principal; }
        public Object gerenciadorDePlugins() { return gerenciador; }
        public void guardaB(Object mundo) { }
        public Object carregarNaPrincipal(Object mundo, int x, int z) { if (lancar != null) { throw lancar; } return devolver; }
        public int dimensao(Object mundo) { return 0; }
        public String nomeDoMundo(Object mundo) { return "world"; }
        public void aviso(String texto, Throwable erro) { avisos.add(texto); }
    }

    /** Delegador: igual a fachada real, mas cria o mundo em "principal" (o GanchosPorta do passo 5 forca contar). */
    static final class Forte implements PortaPonte {
        final PontePortaImpl real = new PontePortaImpl();
        final ConcurrentHashMap<Object, Object> handles = new ConcurrentHashMap<Object, Object>();
        volatile long prazo = 300;
        public void iniciar(JogoPorta jogo) { real.iniciar(jogo); }
        public Object novoMundo(String nome, String modo, long a, long p, long r, boolean t, boolean g, boolean e, Object w) {
            Object h = real.novoMundo(nome, "principal", 100, prazo, 60000, false, g, e, w);
            handles.put(w, h);
            return h;
        }
        public boolean removerMundo(Object mundo) { return real.removerMundo(mundo); }
        public Ticket entrada(Object mundo, int x, int z, boolean s, Object r) { return real.entrada(mundo, x, z, s, r); }
        public Ticket corpo(Object mundo, Ticket t, int x, int z, Object o, int lugar) { return real.corpo(mundo, t, x, z, o, lugar); }
        public void saida(Ticket t) { real.saida(t); }
        public void objetoMontado(Object mundo, int x, int z, Object o) { real.objetoMontado(mundo, x, z, o); }
        public void vaiPublicar(Object mundo, int x, int z, boolean oc) { real.vaiPublicar(mundo, x, z, oc); }
        public void pronto(Object mundo, int x, int z) { real.pronto(mundo, x, z); }
        public void descarregando(Object mundo, int x, int z) { real.descarregando(mundo, x, z); }
        public void fora(Object mundo, int x, int z) { real.fora(mundo, x, z); }
        public int cancelar(Object mundo, int x, int z, Object r) { return real.cancelar(mundo, x, z, r); }
        public boolean emDescarga(Object mundo, int x, int z) { return real.emDescarga(mundo, x, z); }
        public List<String> estado() { return real.estado(); }
        public List<String> pilhas(int n) { return real.pilhas(n); }
        public List<String> quem(int x, int z) { return real.quem(x, z); }
        public long contador(Object mundo, String nome) { return real.contador(mundo, nome); }
    }

    static boolean esperar(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long fim = System.currentTimeMillis() + ms;
        while (!c.getAsBoolean()) {
            if (System.currentTimeMillis() > fim) { return false; }
            Thread.sleep(5);
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        v = new Verifica("TesteFachadaPorta");
        try {
            Files.write(new File("hoshiestar.yml").toPath(), "porta:\n  ligado: true\nj21:\n  ligado: true\n".getBytes("UTF-8"));
            HoshiestarConfig cfg = HoshiestarConfig.carregarPadrao();
            RegistroPorta.registrar(cfg, Correcoes.novoParaTeste());
            v.sim(Porta.LIGADO && !Porta.naoLiga(), "a porta liga (registro feito, pacote 65 presente)");
            forte();
            identidade();
            descarga();
            corrida();
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static void checar(String nome, boolean ok, String det) {
        v.sim(ok, nome + (det == null ? "" : "  [" + det + "]"));
    }

    /** Caminhos dormentes (modo principal): a traducao Bilhete -> Ticket da fachada e o catch dos ganchos. */
    static void forte() throws Exception {
        final Jogo jogo = new Jogo();
        final Forte f = new Forte();
        GanchosPorta.instalarParaTeste(jogo, f);
        f.real.portas().fimDoPrimeiroTick();

        // A1: prazo vencido -> volta: o Ticket TEM de sair com releia (I14 pela fachada real)
        final Object w1 = new Object();
        final Ticket[] t1 = new Ticket[1];
        Thread fora1 = new Thread(() -> { t1[0] = GanchosPorta.entradaCps(w1, 1, 1, true, null); GanchosPorta.saida(t1[0]); }, "sonda-fora-1");
        fora1.start();
        fora1.join(8000);
        checar("A1 volta pelo prazo (nucleo real, fachada real): Ticket com releia=true e acao EXECUTAR",
                !fora1.isAlive() && t1[0] != null && GanchosPorta.releia(t1[0]) && !GanchosPorta.desvia(t1[0]),
                t1[0] == null ? "ticket null" : "releia=" + t1[0].releia + " acao=" + t1[0].acao + " volta_prazo=" + f.real.contador(f.handles.get(w1), "executa.volta_prazo"));

        // A3: ENTREGUE com objeto
        f.prazo = 60000;
        final Object w2 = new Object();
        jogo.devolver = "CHUNK-DA-PRINCIPAL";
        final Ticket[] t3 = new Ticket[1];
        Thread fora3 = new Thread(() -> { t3[0] = GanchosPorta.entradaCps(w2, 3, 3, true, null); GanchosPorta.saida(t3[0]); }, "sonda-fora-3");
        fora3.start();
        boolean naFila3 = esperar(() -> f.handles.get(w2) != null && ((PortaMundo) f.handles.get(w2)).tamanhoFila() == 1, 5000);
        int d3 = ((PortaMundo) f.handles.get(w2)).drenar();
        fora3.join(5000);
        checar("A3 ENTREGUE: Ticket com acao ENTREGUE e o objeto da principal",
                naFila3 && d3 == 1 && t3[0] != null && GanchosPorta.desvia(t3[0]) && GanchosPorta.objeto(t3[0]) == jogo.devolver,
                "naFila=" + naFila3 + " drenados=" + d3 + (t3[0] == null ? " ticket null" : " acao=" + t3[0].acao + " objeto=" + t3[0].objeto));

        // A2: a carga drenada LANCA na principal (ex.: ReportedException da geracao). O nucleo relanca o MESMO Throwable na
        // thread que pediu (porta-nucleo.md secao 3.4). O que o gancho do passo 5 faz com isso?
        final RuntimeException doJogo = new IllegalStateException("erro DO JOGO: geracao falhou na principal");
        jogo.lancar = doJogo;
        final Ticket[] t2 = new Ticket[1];
        final Throwable[] visto = new Throwable[1];
        final boolean[] voltou = new boolean[1];
        long errosAntes = GanchosPorta.errosDeGancho();
        Thread fora2 = new Thread(() -> {
            try {
                t2[0] = GanchosPorta.entradaCps(w2, 2, 2, true, null);
                voltou[0] = true;
            } catch (Throwable e) {
                visto[0] = e;
            }
        }, "sonda-fora-2");
        fora2.start();
        boolean naFila2 = esperar(() -> ((PortaMundo) f.handles.get(w2)).tamanhoFila() == 1, 5000);
        int d2 = ((PortaMundo) f.handles.get(w2)).drenar();
        fora2.join(5000);
        long errosDepois = GanchosPorta.errosDeGancho();
        System.out.println("  A2 fatos: naFila=" + naFila2 + " drenados=" + d2 + " excecaoVistaPorQuemPediu=" + visto[0] + " entradaCpsVoltouNormal=" + voltou[0]
                + " ticket=" + t2[0] + " errosDeGancho " + errosAntes + " -> " + errosDepois
                + " erro_na_carga_drenada=" + f.real.contador(f.handles.get(w2), "erro_na_carga_drenada") + " executa.entregue=" + f.real.contador(f.handles.get(w2), "executa.entregue"));
        checar("A2 a excecao do JOGO (carga drenada que lancou na principal) chega a quem pediu, e nao e contada como erro NOSSO",
                visto[0] == doJogo && errosDepois == errosAntes,
                "visto=" + visto[0] + "; o gancho devolveu ticket null=" + (voltou[0] && t2[0] == null) + " (ticket null = o involucro carrega o chunk de novo, nesta thread de fora, sem registro)");
        jogo.lancar = null;
    }

    /** Identidade de thread PELA FACHADA real (o QuemE anonimo de PontePortaImpl.iniciar), em modo principal. */
    static void identidade() throws Exception {
        final Jogo jogo = new Jogo();
        jogo.gerenciador = new Object();
        final Forte f = new Forte();
        f.prazo = 3000;
        GanchosPorta.instalarParaTeste(jogo, f);
        f.real.portas().fimDoPrimeiroTick();
        final Object w = new Object();
        // (a) thread de E/S de chunks: nunca entrega (a principal pode estar esperando a etapa 1 dela: travariam)
        final Ticket[] ta = new Ticket[1];
        final long[] ms = new long[2];
        Thread es = new Thread(() -> { long t0 = System.nanoTime(); ta[0] = GanchosPorta.entradaCps(w, 1, 1, true, null); ms[0] = (System.nanoTime() - t0) / 1000000L; GanchosPorta.saida(ta[0]); }, "Chunk I/O Executor Thread-7");
        es.start();
        es.join(10000);
        Object h = f.handles.get(w);
        checar("C1 excecao (a) pela fachada: a thread 'Chunk I/O Executor Thread-N' executa na hora (nao entrega, nao espera a principal)",
                !es.isAlive() && f.real.contador(h, "executa.es") == 1 && f.real.contador(h, "entregues") == 0 && ms[0] < 1000,
                "executa.es=" + f.real.contador(h, "executa.es") + " entregues=" + f.real.contador(h, "entregues") + " esperou " + ms[0] + " ms" + (ta[0] != null ? " releia=" + ta[0].releia : ""));
        // (b) thread que segura o monitor do gerenciador de plugins
        final Ticket[] tb = new Ticket[1];
        Thread pl = new Thread(() -> { synchronized (jogo.gerenciador) { long t0 = System.nanoTime(); tb[0] = GanchosPorta.entradaCps(w, 2, 2, true, null); ms[1] = (System.nanoTime() - t0) / 1000000L; GanchosPorta.saida(tb[0]); } }, "sonda-plugin-async");
        pl.start();
        pl.join(10000);
        checar("C2 excecao (b) pela fachada: a thread que segura o monitor do gerenciador de plugins executa na hora",
                !pl.isAlive() && f.real.contador(h, "executa.gerenciador") == 1 && f.real.contador(h, "entregues") == 0 && ms[1] < 1000,
                "executa.gerenciador=" + f.real.contador(h, "executa.gerenciador") + " entregues=" + f.real.contador(h, "entregues") + " esperou " + ms[1] + " ms");
    }

    /** Caminho ATIVO: N threads descobrem o MESMO mundo novo ao mesmo tempo (GanchosPorta.mundo): um so PortaMundo, nenhuma contagem perdida. */
    static void corrida() throws Exception {
        final Jogo jogo = new Jogo();
        final PontePortaImpl real = new PontePortaImpl();
        GanchosPorta.instalarParaTeste(jogo, real);
        int rodadas = 300, nt = 8, ruins = 0, perdidas = 0;
        for (int r = 0; r < rodadas; r++) {
            final Object w = new Object();
            final java.util.concurrent.CyclicBarrier b = new java.util.concurrent.CyclicBarrier(nt);
            final int rr = r;
            Thread[] ts = new Thread[nt];
            for (int i = 0; i < nt; i++) {
                final int ii = i;
                ts[i] = new Thread(() -> {
                    try { b.await(); } catch (Exception e) { }
                    for (int k = 0; k < 20; k++) {
                        Ticket t = GanchosPorta.entradaCps(w, ii, k, true, null);
                        GanchosPorta.corpoOriginal(w, ii, k);
                        GanchosPorta.vaiPublicar(w, ii, k, false);
                        GanchosPorta.pronto(w, ii, k);
                        GanchosPorta.saida(t);
                    }
                }, "sonda-corrida-" + i);
                ts[i].start();
            }
            for (Thread t : ts) { t.join(10000); }
            int vivos = real.portas().mundos().size();
            long pedidos = 0;
            for (PortaMundo m : real.portas().mundos()) { pedidos += m.contadores().foto().getOrDefault("pedidos", 0L); if (m.tamanhoRegistro() != 0) { ruins++; } }
            if (vivos != 1) { ruins++; }
            if (pedidos != nt * 20) { perdidas++; }
            GanchosPorta.mundoDescarregado(w);
            if (real.portas().mundos().size() != 0 || GanchosPorta.mundosConhecidos() != 0) { ruins++; }
        }
        checar("D1 corrida de criacao do mundo (8 threads x 300 mundos): um so PortaMundo por mundo, registro vazio, e o Unload tira tudo", ruins == 0, "ruins=" + ruins);
        checar("D2 nenhuma contagem perdida na corrida de criacao (pedidos = 160 por mundo)", perdidas == 0, "mundos com contagem errada=" + perdidas + " de " + rodadas);
    }

    /** Caminho ATIVO (modo contar, fachada real sem delegador): o que sobra depois do WorldEvent.Unload. */
    static void descarga() throws Exception {
        final Jogo jogo = new Jogo();
        PontePortaImpl real = new PontePortaImpl();
        GanchosPorta.instalarParaTeste(jogo, real);
        Object w = new Object();
        WeakReference<Object> ref = new WeakReference<>(w);
        Ticket t = GanchosPorta.entradaCps(w, 1, 1, true, null);
        GanchosPorta.corpoOriginal(w, 1, 1);
        GanchosPorta.vaiPublicar(w, 1, 1, true); // uma publicacao por cima: o dado que o modo contar existe para medir
        GanchosPorta.pronto(w, 1, 1);
        GanchosPorta.saida(t);
        String antes = String.join(" | ", GanchosPorta.info().estado());
        boolean tinha = antes.contains("publicacao_por_cima=1");
        GanchosPorta.mundoDescarregado(w); // WorldEvent.Unload
        String depois = String.join(" | ", jogo.avisos);
        System.out.println("  B1 estado antes : " + antes);
        System.out.println("  B1 avisos depois: " + depois);
        checar("B1 depois do Unload os contadores finais do mundo descarregado vao ao log (estado e pilhas do mundo somem da lista)",
                tinha && depois.contains("contadores finais") && depois.contains("publicacao_por_cima=1"), "tinha=" + tinha);

        // gancho atrasado: callStage2 pendente do tick assincrono, ou mod que guardou o WorldServer velho
        Ticket e2 = GanchosPorta.etapa2(w, 5, 5, new Object());
        GanchosPorta.saida(e2);
        int conhecidos = GanchosPorta.mundosConhecidos();
        int naLista = real.portas().mundos().size();
        w = null;
        t = null;
        e2 = null;
        for (int i = 0; i < 10 && ref.get() != null; i++) { System.gc(); Thread.sleep(50); }
        checar("B2 um gancho que chega DEPOIS do Unload nao prende o mundo (mapa MUNDOS, lista do nucleo, objeto World coletavel)",
                conhecidos == 0 && naLista == 0 && ref.get() == null,
                "mundosConhecidos=" + conhecidos + " mundosNoNucleo=" + naLista + " WorldColetavel=" + (ref.get() == null));
        int base = GanchosPorta.mundosConhecidos();
        for (int i = 0; i < 1000; i++) {
            Object d = new Object();
            Ticket x = GanchosPorta.entradaCps(d, 1, 1, true, null);
            GanchosPorta.saida(x);
            GanchosPorta.mundoDescarregado(d);
            GanchosPorta.vchmRemove(d, 1, 1); // um gancho atrasado por dimensao
        }
        checar("B3 1000 dimensoes carregadas, descarregadas e com um gancho atrasado cada: a lista nao cresce",
                GanchosPorta.mundosConhecidos() == base && real.portas().mundos().size() <= 1,
                "mundosConhecidos=" + GanchosPorta.mundosConhecidos() + " mundosNoNucleo=" + real.portas().mundos().size());
    }

}
