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

import hoshiestar.api.Log;
import hoshiestar.ponte21.ErroDoJogo;
import hoshiestar.ponte21.JogoPorta;
import hoshiestar.ponte21.Ponte21;
import hoshiestar.ponte21.PortaPonte;
import hoshiestar.ponte21.Ticket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Os ganchos da porta de carga de chunk (Degrau C, passo 5): o que as linhas {@code // Hoshiestar} de
 * {@code ChunkProviderServer}, {@code ChunkIOProvider}, {@code CraftWorld}, {@code VanillaChunkHashMap} e
 * {@code AnvilChunkLoader} chamam. Bytecode 52, so JDK e a fachada {@code hoshiestar.ponte21}: nao cita o Minecraft (o mundo
 * do jogo e um {@code Object}) nem classe do pacote 65 (a porta e a {@link PortaPonte}, carregada por nome e reflexao; o jogo e
 * {@code hoshiestar.porta.JogoPortaMc}, que cita o Minecraft e e criado so aqui, por nome).
 * <p>
 * Regras:
 * <ul>
 * <li>Quem chama checa {@code Porta.LIGADO && !Porta.naoLiga()} antes (desligado = nenhuma linha nova roda alem desse teste
 * barato). Aqui dentro {@code naoLiga()} e conferido de novo: antes do registro do boot a porta NAO liga (pendencia 36b).</li>
 * <li>So o modo {@code contar} roda neste passo (o dreno no tick e do passo 6): o mundo cuja configuracao pedir outro modo
 * fica em {@code contar}, com aviso.</li>
 * <li>Nenhum gancho lanca para o jogo, salvo o {@code ErroAninhado} do nucleo (um {@code Error}, so no modo
 * {@code corrigir}); qualquer outra falha nossa conta em {@link #errosDeGancho()}, avisa uma vez e o gancho vira nada.</li>
 * <li>Sem trava nossa na via quente (mapa {@code ConcurrentHashMap}); o {@code synchronized} so cria a fachada, uma vez.</li>
 * </ul>
 */
public final class GanchosPorta {

    private static final String CLASSE_PONTE = "hoshiestar.j21.porta.PontePortaImpl";
    private static final String CLASSE_JOGO = "hoshiestar.porta.JogoPortaMc";

    /** Mundo coberto pela porta -> handle do mundo na fachada; {@link #NENHUM} = mundo fora da porta. */
    private static final Object NENHUM = new Object();
    private static final ConcurrentHashMap<Object, Object> MUNDOS = new ConcurrentHashMap<Object, Object>();

    /** Mundos que ja receberam {@code WorldEvent.Unload}: um gancho atrasado nao os recria (pendencia 36g). Chave fraca. */
    private static final Set<Object> DESCARREGADOS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<Object, Boolean>()));

    private static volatile PortaPonte ponte;
    private static volatile JogoPorta jogo;
    private static volatile boolean falhou;
    private static volatile String motivoFalha;

    private static final AtomicLong ERROS = new AtomicLong();
    private static final AtomicLong VCHM_ADD = new AtomicLong();
    private static final AtomicLong VCHM_SOBRE = new AtomicLong();
    private static final AtomicLong VCHM_REMOVE = new AtomicLong();
    private static final AtomicLong VCHM_REMOVE_FORA = new AtomicLong();
    private static final int AMOSTRAS = 16;
    private static final int INTERVALO = 256;
    private static final AtomicReferenceArray<String[]> AMOSTRAS_SOBRE = new AtomicReferenceArray<String[]>(AMOSTRAS);
    private static final AtomicReferenceArray<String[]> AMOSTRAS_REMOVE = new AtomicReferenceArray<String[]>(AMOSTRAS);

    private GanchosPorta() {
    }

    // ---- fachada e mundos -----------------------------------------------------------------------------------------------

    /** So testes: instala a fachada e o jogo (sem passar pelo carregamento por nome). */
    public static void instalarParaTeste(JogoPorta j, PortaPonte p) {
        synchronized (GanchosPorta.class) {
            if (p != null && j != null) {
                p.iniciar(j);
            }
            jogo = j;
            ponte = p;
            falhou = false;
            motivoFalha = null;
            MUNDOS.clear();
            DESCARREGADOS.clear();
            ERROS.set(0);
            VCHM_ADD.set(0);
            VCHM_SOBRE.set(0);
            VCHM_REMOVE.set(0);
            VCHM_REMOVE_FORA.set(0);
        }
    }

    private static PortaPonte ponte() {
        PortaPonte p = ponte;
        if (p != null || falhou) {
            return p;
        }
        synchronized (GanchosPorta.class) {
            if (ponte != null || falhou) {
                return ponte;
            }
            try {
                String recusa = Ponte21.motivoDeRecusa();
                if (recusa != null) {
                    falhar("o pacote Java 21 nao esta disponivel: " + recusa, null);
                    return null;
                }
                ClassLoader cl = GanchosPorta.class.getClassLoader();
                JogoPorta j = (JogoPorta) Class.forName(CLASSE_JOGO, true, cl).getDeclaredConstructor().newInstance();
                PortaPonte pp = (PortaPonte) Class.forName(CLASSE_PONTE, true, cl).getDeclaredConstructor().newInstance();
                pp.iniciar(j);
                jogo = j;
                ponte = pp;
                Log.info("porta: ganchos ativos (pacote Java 21 carregado; so o modo contar neste passo)");
            } catch (Throwable t) {
                falhar("nao consegui carregar a fachada da porta: " + t, t);
            }
            return ponte;
        }
    }

    private static void falhar(String motivo, Throwable t) {
        falhou = true;
        motivoFalha = motivo;
        Log.erro("porta: " + motivo + " (nenhum gancho da porta roda)", t);
    }

    /**
     * Desligado (porta.ligado: false) ou sem condicao de ligar (registro do boot nao rodou, recusa): nenhum gancho faz nada.
     * Quem chama ja checa isto, mas a defesa daqui nao pode depender so dele ({@code naoLiga()} da false quando desligado).
     */
    private static boolean desligada() {
        return !Porta.LIGADO || Porta.naoLiga();
    }

    private static Object mundo(Object world) {
        if (world == null || desligada()) {
            return null;
        }
        Object h = MUNDOS.get(world);
        if (h == null) {
            final PortaPonte p = ponte();
            if (p == null) {
                return null;
            }
            h = MUNDOS.get(world);
            if (h == null) {
                if (DESCARREGADOS.contains(world)) {
                    return null; // ja recebeu o Unload: gancho atrasado (callStage2 pendente, mod com o WorldServer velho)
                }
                Object novo = criarMundo(p, world);
                Object antes = MUNDOS.putIfAbsent(world, novo);
                if (antes != null) {
                    if (novo != NENHUM) {
                        p.removerMundo(novo); // outra thread criou primeiro: a porta duplicada sai da lista
                    }
                    h = antes;
                } else {
                    h = novo;
                }
                if (DESCARREGADOS.contains(world)) { // o Unload rodou no meio: nao deixa o mundo preso
                    MUNDOS.remove(world);
                    if (h != NENHUM && h != null) {
                        p.removerMundo(h);
                    }
                    return null;
                }
            }
        }
        return h == NENHUM ? null : h;
    }

    private static Object criarMundo(PortaPonte p, Object w) {
        ParametrosPorta par = Porta.parametros();
        Recusas.Resultado r = Porta.recusas();
        JogoPorta j = jogo;
        if (par == null || r == null || j == null) {
            return NENHUM;
        }
        int dim = j.dimensao(w);
        String nome = j.nomeDoMundo(w);
        String[] m = Recusas.modoEfetivo(par, r, dim, nome);
        if ("desligado".equals(m[0]) || "fora".equals(m[0])) {
            return NENHUM;
        }
        String modo = m[0];
        if (!ParametrosPorta.CONTAR.equals(modo)) {
            Log.aviso("porta: mundo " + dim + " (" + nome + ") pediu o modo " + modo + ", mas so o modo contar existe neste passo (o dreno no tick e do passo 6); fica em contar");
            modo = ParametrosPorta.CONTAR;
        }
        return p.novoMundo(dim + ":" + (nome == null ? "?" : nome), modo, par.avisoEsperaMs, par.prazoMs, par.recuoS * 1000L,
                par.travaNaoEntrega, !"contar".equals(par.aninhadoGeracao), "devolver".equals(par.aninhadoEtapa2), w);
    }

    private static void erro(String onde, Throwable t) {
        if (ERROS.getAndIncrement() < 5) {
            Log.erro("porta: erro no gancho " + onde + " (o gancho foi ignorado; o jogo segue como hoje)", t);
        }
    }

    /** Falhas nossas (nao do jogo) nos ganchos desde o boot. */
    public static long errosDeGancho() {
        return ERROS.get();
    }

    // ---- involucros (try/finally) ---------------------------------------------------------------------------------------

    /**
     * {@code CPS.loadChunk(II,Runnable)}, depois da guarda do B e so se o chunk nao esta no mapa. {@code sincrona} false =
     * pedido assincrono com o chunk no disco. null = a porta nao cobre este pedido (nada a fazer, nada a tirar).
     */
    public static Ticket entradaCps(Object world, int x, int z, boolean sincrona, Object runnable) {
        try {
            Object m = mundo(world);
            return m == null ? null : ponte.entrada(m, x, z, sincrona, runnable);
        } catch (ErroDoJogo e) {
            throw GanchosPorta.<RuntimeException>relancar(e.causa); // o erro do JOGO chega a quem pediu, como hoje
        } catch (Exception e) {
            erro("entrada", e);
            return aposFalha();
        } catch (LinkageError e) {
            erro("entrada", e);
            return aposFalha();
        }
    }

    /**
     * Falha nossa depois de a thread poder ter esperado (ex.: a guarda do B lancou na volta): bilhete sem bilhete do nucleo,
     * so com "releia o mapa", para o involucro nao publicar por cima do que a principal carregou (I14).
     */
    private static Ticket aposFalha() {
        Ticket t = new Ticket();
        t.releia = true;
        return t;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T relancar(Throwable t) throws T {
        throw (T) t;
    }

    /** {@code CW.loadChunk(x, z, false)}: pedido sincrono (a carga e por {@code safeLoadChunk}). */
    public static Ticket entradaCw(Object world, int x, int z) {
        return entradaCps(world, x, z, true, null);
    }

    /** Depois de {@code entradaCw} e da releitura, antes de {@code safeLoadChunk}: o corpo comeca (X passa a "carregando"). */
    public static void corpoCw(Ticket t, int x, int z) {
        if (t == null) {
            return;
        }
        try {
            ponte.corpo(t.mundo, t, x, z, null, Ticket.LUGAR_CW);
        } catch (Exception e) {
            erro("corpo CW", e);
        } catch (LinkageError e) {
            erro("corpo CW", e);
        }
    }

    /**
     * {@code CIP.callStage2}, depois do teste de null: o corpo da etapa 2 comeca. Devolve o bilhete com a entrada nova (so se
     * o tick assincrono chamou sem entrada), que o {@code finally} do chamador entrega a {@link #saida}; null se a porta nao
     * cobre o mundo.
     */
    public static Ticket etapa2(Object world, int x, int z, Object chunk) {
        try {
            Object m = mundo(world);
            return m == null ? null : ponte.corpo(m, null, x, z, chunk, Ticket.LUGAR_ETAPA2);
        } catch (Exception e) {
            erro("etapa2", e);
        } catch (LinkageError e) {
            erro("etapa2", e);
        }
        return null;
    }

    /** {@code CPS.originalLoadChunk}, depois de ler o mapa, se o chunk nao esta nele. So {@code invokestatic void} (R14). */
    public static void corpoOriginal(Object world, int x, int z) {
        try {
            Object m = mundo(world);
            if (m != null) {
                ponte.corpo(m, null, x, z, null, Ticket.LUGAR_ORIGINAL);
            }
        } catch (Exception e) {
            erro("corpo original", e);
        } catch (LinkageError e) {
            erro("corpo original", e);
        }
    }

    /** O bilhete manda reler o mapa antes de carregar (as voltas; regra I14)? */
    public static boolean releia(Ticket t) {
        return t != null && t.releia;
    }

    /** O bilhete manda NAO carregar (ENTREGUE, DEVOLVER ou CANCELADO)? */
    public static boolean desvia(Ticket t) {
        return t != null && t.acao != Ticket.EXECUTAR;
    }

    /** O pedido assincrono foi cancelado antes de comecar (nao carrega nem roda o Runnable)? */
    public static boolean cancelado(Ticket t) {
        return t != null && t.acao == Ticket.CANCELADO;
    }

    /** O objeto a devolver (ENTREGUE, DEVOLVER), ou null. */
    public static Object objeto(Ticket t) {
        return t == null ? null : t.objeto;
    }

    /** No {@code finally} do involucro, na mesma thread. Nunca lanca. */
    public static void saida(Ticket t) {
        if (t == null) {
            return;
        }
        try {
            ponte.saida(t);
        } catch (Exception e) {
            erro("saida", e);
        } catch (LinkageError e) {
            erro("saida", e);
        }
    }

    // ---- ganchos void ----------------------------------------------------------------------------------------------------

    /** "Vai publicar": logo antes de pôr (x, z) no mapa. {@code ocupadaPorOutro}: ja ha objeto na coordenada. */
    public static void vaiPublicar(Object world, int x, int z, boolean ocupadaPorOutro) {
        try {
            Object m = mundo(world);
            if (m != null) {
                ponte.vaiPublicar(m, x, z, ocupadaPorOutro);
            }
        } catch (Exception e) {
            erro("vai publicar", e);
        } catch (LinkageError e) {
            erro("vai publicar", e);
        }
    }

    /** "Pronto": (x, z) esta no mapa. */
    public static void pronto(Object world, int x, int z) {
        try {
            Object m = mundo(world);
            if (m != null) {
                ponte.pronto(m, x, z);
            }
        } catch (Exception e) {
            erro("pronto", e);
        } catch (LinkageError e) {
            erro("pronto", e);
        }
    }

    /** {@code ACL.loadChunk} montou o objeto; {@code objeto == null} limpa (a leitura falhou: {@code safeLoadChunk} vai devolver null). */
    public static void objetoMontado(Object world, int x, int z, Object objeto) {
        try {
            Object m = mundo(world);
            if (m != null) {
                ponte.objetoMontado(m, x, z, objeto);
            }
        } catch (Exception e) {
            erro("objeto montado", e);
        } catch (LinkageError e) {
            erro("objeto montado", e);
        }
    }

    /** {@code unloadQueuedChunks}: antes de {@code onChunkUnload}. */
    public static void descarregando(Object world, int x, int z) {
        try {
            Object m = mundo(world);
            if (m != null) {
                ponte.descarregando(m, x, z);
            }
        } catch (Exception e) {
            erro("descarregando", e);
        } catch (LinkageError e) {
            erro("descarregando", e);
        }
    }

    /** {@code unloadQueuedChunks}: o chunk saiu do mapa e da lista. */
    public static void fora(Object world, int x, int z) {
        try {
            Object m = mundo(world);
            if (m != null) {
                ponte.fora(m, x, z);
            }
        } catch (Exception e) {
            erro("fora", e);
        } catch (LinkageError e) {
            erro("fora", e);
        }
    }

    /**
     * Cancelamento de pedido assincrono (como {@code ChunkIOExecutor.dropQueuedChunkLoad(world, x, z, runnable)}): so o pedido
     * cujo Runnable e este. Nada o chama ainda neste passo (a ligacao e do passo 6); o nucleo ja distingue o Runnable.
     */
    public static int cancelar(Object world, int x, int z, Object runnable) {
        try {
            Object m = mundo(world);
            return m == null ? 0 : ponte.cancelar(m, x, z, runnable);
        } catch (Exception e) {
            erro("cancelar", e);
        } catch (LinkageError e) {
            erro("cancelar", e);
        }
        return 0;
    }

    /** {@code WorldEvent.Unload}: tira o mundo da porta (senao a lista de mundos so cresce; pendencia 36g). */
    public static void mundoDescarregado(Object world) {
        try {
            if (world != null) {
                DESCARREGADOS.add(world);
            }
            Object h = world == null ? null : MUNDOS.remove(world);
            PortaPonte p = ponte;
            if (h != null && h != NENHUM && p != null) {
                p.removerMundo(h);
            }
        } catch (Exception e) {
            erro("mundo descarregado", e);
        } catch (LinkageError e) {
            erro("mundo descarregado", e);
        }
    }

    /** Quantos mundos a porta conhece agora (cobertos ou fora). So testes e comando. */
    public static int mundosConhecidos() {
        return MUNDOS.size();
    }

    // ---- fachada VCHM (segundo controle) ---------------------------------------------------------------------------------

    /** {@code VCHM.add}, antes de pôr: {@code velho} = o que ja esta na coordenada (ou null). Outro objeto: so conta, com pilha. */
    public static void vchmAdd(Object world, int x, int z, Object velho, Object novo) {
        try {
            if (mundo(world) == null) {
                return;
            }
            VCHM_ADD.incrementAndGet();
            if (velho != null && velho != novo) {
                amostrar(VCHM_SOBRE, AMOSTRAS_SOBRE, x, z);
            }
        } catch (Exception e) {
            erro("vchm add", e);
        } catch (LinkageError e) {
            erro("vchm add", e);
        }
    }

    /** {@code VCHM.remove}: saida de chunk; fora do caminho 4 (nao registrada como "descarregando") conta com pilha. */
    public static void vchmRemove(Object world, int x, int z) {
        try {
            Object m = mundo(world);
            if (m == null) {
                return;
            }
            VCHM_REMOVE.incrementAndGet();
            if (!ponte.emDescarga(m, x, z)) {
                amostrar(VCHM_REMOVE_FORA, AMOSTRAS_REMOVE, x, z);
            }
        } catch (Exception e) {
            erro("vchm remove", e);
        } catch (LinkageError e) {
            erro("vchm remove", e);
        }
    }

    private static void amostrar(AtomicLong conta, AtomicReferenceArray<String[]> anel, int x, int z) {
        long n = conta.getAndIncrement();
        if (n >= AMOSTRAS && n % INTERVALO != 0) {
            return;
        }
        StackTraceElement[] st = new Throwable().getStackTrace();
        int ate = Math.min(st.length, 26);
        String[] linhas = new String[Math.max(ate - 1, 1)];
        linhas[0] = "(" + x + ", " + z + ") na thread " + Thread.currentThread().getName();
        for (int i = 2; i < ate; i++) {
            linhas[i - 1] = st[i].toString(); // 0 = amostrar, 1 = o gancho: o interessante comeca em quem o chamou
        }
        anel.set((int) (n % AMOSTRAS), linhas);
    }

    public static long vchmSobre() {
        return VCHM_SOBRE.get();
    }

    public static long vchmRemoveFora() {
        return VCHM_REMOVE_FORA.get();
    }

    public static long vchmAdds() {
        return VCHM_ADD.get();
    }

    // ---- comando -------------------------------------------------------------------------------------------------------

    /** O que {@code hoshie porta estado|pilhas|quem} mostra da porta ativa. Nunca null; sem fachada, explica por que. */
    public static ComandoPorta.InfoPorta info() {
        return new ComandoPorta.InfoPorta() {
            @Override
            public List<String> estado() {
                List<String> o = new ArrayList<String>();
                PortaPonte p = ponte;
                o.add("ganchos (bytecode 52): " + (p == null ? semFachada() : "fachada ativa") + "; erros nossos nos ganchos " + ERROS.get()
                        + "; fachada VCHM: add " + VCHM_ADD.get() + " (sobre outro objeto " + VCHM_SOBRE.get() + "), remove " + VCHM_REMOVE.get()
                        + " (fora do caminho 4: " + VCHM_REMOVE_FORA.get() + "); mundos conhecidos " + MUNDOS.size());
                if (p != null) {
                    o.addAll(p.estado());
                }
                return o;
            }

            @Override
            public List<String> pilhas(int n) {
                List<String> o = new ArrayList<String>();
                PortaPonte p = ponte;
                if (p == null) {
                    o.add("porta pilhas: " + semFachada());
                    return o;
                }
                o.addAll(p.pilhas(n));
                juntar(o, "VCHM.add sobre outro objeto", VCHM_SOBRE.get(), AMOSTRAS_SOBRE, n);
                juntar(o, "VCHM.remove fora do caminho 4", VCHM_REMOVE_FORA.get(), AMOSTRAS_REMOVE, n);
                return o;
            }

            @Override
            public List<String> quem(int x, int z) {
                List<String> o = new ArrayList<String>();
                PortaPonte p = ponte;
                if (p == null) {
                    o.add("porta quem: " + semFachada());
                    return o;
                }
                o.addAll(p.quem(x, z));
                return o;
            }
        };
    }

    private static String semFachada() {
        if (falhou) {
            return "a fachada da porta nao carregou (" + motivoFalha + ")";
        }
        String m = Porta.motivoNaoLiga();
        if (!Porta.LIGADO) {
            return "porta.ligado: false (nenhum gancho roda)";
        }
        return m != null ? "a porta nao liga (" + m + ")" : "ainda nenhum chunk passou pelos ganchos (a fachada nasce no primeiro pedido)";
    }

    private static void juntar(List<String> o, String titulo, long vistos, AtomicReferenceArray<String[]> anel, int n) {
        if (vistos == 0) {
            return;
        }
        o.add("  " + titulo + ": " + vistos + " visto(s)");
        int k = 0;
        for (int i = 0; i < anel.length() && k < n; i++) {
            String[] a = anel.get(i);
            if (a == null) {
                continue;
            }
            k++;
            o.add("    " + a[0]);
            for (int j = 1; j < a.length; j++) {
                o.add("      " + a[j]);
            }
        }
    }
}
