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
package hoshiestar.j21.porta;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Nucleo da porta unica de carga de chunk de UM mundo (Degrau C, passo 4; docs/13 §2 a §4, §10). Sem Minecraft: o jogo
 * entra por {@link CargaNaPrincipal} e {@link GuardaB}; a identidade da thread por {@link QuemE}; a regra A10 por
 * {@link SeguraTrava}. Contrato completo, invariantes e quem chama o que: {@code servidor/src/docs/porta-nucleo.md}.
 * <p>
 * <b>Sem trava nossa.</b> O estado compartilhado e um {@link ConcurrentHashMap} (registro), uma
 * {@link ConcurrentLinkedQueue} (fila do dreno), o estado atomico de cada {@link Pedido}, campos volateis e contadores
 * {@code LongAdder}. Nenhum metodo segura monitor ou {@code Lock} da porta ao chamar o jogo ({@code carga}, {@code guarda},
 * {@code diario}, {@code quem}, {@code trava}, gancho de teste).
 * <p>
 * <b>A unica espera da porta</b> e a da thread de fora pela principal, dentro de {@link #entrada} (§3.3): em fatias de
 * {@code aviso_espera_ms}; com prazo {@code prazo_ms} so enquanto o pedido esta NA_FILA; depois de a principal comecar,
 * espera o fim. Pedido aninhado e pedido cruzado nunca esperam.
 */
public final class PortaMundo {

    /** Onde o corpo da carga comeca ({@link #comecoCorpo}). */
    public enum Lugar {
        /** {@code CIP.callStage2}, depois do teste de null (o objeto do chunk ja existe). Forma livre: tem finally. */
        ETAPA2,
        /** {@code CPS.originalLoadChunk}: forma presa (R14), sem finally. Entrada nova nasce "sem finally". */
        ORIGINAL,
        /** O involucro de {@code CW.loadChunk(x, z, false)}, logo antes de {@code safeLoadChunk}. Forma livre. */
        CW
    }

    /** Janela dos 3 erros do nosso codigo (§10). */
    static final long JANELA_ERROS_NANOS = TimeUnit.MINUTES.toNanos(1);
    /** Erros do nosso codigo na janela que rebaixam o mundo para contar (§10). */
    static final int ERROS_PARA_REBAIXAR = 3;

    private static final Bilhete ENTREGAR = Bilhete.cancelado();
    private static final Bilhete PASSAR_GUARDA_TRAVA = Bilhete.cancelado();

    /** Nome do mundo (log e comando). */
    public final String nome;
    private final Portas portas;
    private final GuardaB guarda;
    private final CargaNaPrincipal carga;
    private final AtomicReference<Modo> modo;
    private volatile String motivoModo = "";
    private final Parametros params;
    private final ConcurrentHashMap<Long, Entrada> reg = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Pedido> fila = new ConcurrentLinkedQueue<>();
    private final Contadores cont = new Contadores();
    private final Amostras amostras = new Amostras();
    private final AtomicLongArray errosNanos = new AtomicLongArray(ERROS_PARA_REBAIXAR);
    private final AtomicLong errosVistos = new AtomicLong();

    PortaMundo(Portas portas, String nome, Modo modo, Parametros params, GuardaB guarda, CargaNaPrincipal carga) {
        if (portas == null || nome == null || modo == null || params == null || guarda == null || carga == null) {
            throw new IllegalArgumentException("PortaMundo: argumento nulo");
        }
        this.portas = portas;
        this.nome = nome;
        this.modo = new AtomicReference<>(modo);
        this.params = params;
        this.guarda = guarda;
        this.carga = carga;
    }

    /** Chave do chunk no registro: x nos 32 bits altos, z nos baixos. */
    public static long chave(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    // =====================================================================================================================
    // Involucro de forma livre (CPS.loadChunk depois da guarda do B, CW.loadChunk(x, z, false), dreno)
    // =====================================================================================================================

    /**
     * Pedido do chunk (x, z) que NAO esta no mapa do jogo. Chamado no comeco do involucro, por qualquer thread, depois da
     * guarda do B; o bilhete devolvido vai a {@link #saida} no {@code finally} do involucro, na mesma thread.
     * <ul>
     * <li>X "carregando" com dono = esta thread: pedido aninhado; nunca espera. Contar/principal: EXECUTAR (como hoje).
     * Corrigir: DEVOLVER o objeto em construcao, ou lanca {@link ErroAninhado} (marca a entrada).</li>
     * <li>X "pedido" com dono = esta thread: o mesmo pedido continuando; EXECUTAR sem registrar.</li>
     * <li>Senao, "quem executa" ({@link Portas#quemExecuta}): executa aqui (EXECUTAR; com {@code sincrona}, registra X
     * "pedido" com dono = esta thread, se ninguem mais o tem) ou entrega ao dreno e espera (ENTREGUE, CANCELADO, ou,
     * depois de prazo, parada ou rebaixamento, volta pela guarda do B e EXECUTAR com {@link Bilhete#releiaMapa()}). A A10
     * (TRAVA) tambem volta pela guarda e tambem sai com {@code releiaMapa()}: o involucro tem de reler o mapa.</li>
     * </ul>
     *
     * @param sincrona false = pedido assincrono com o chunk no disco (CPS:192-195): nao registra nada (a entrada nasce
     *                 na etapa 2)
     * @throws ErroAninhado no corrigir, pedido aninhado na geracao (ou na etapa 2 com {@code aninhado_etapa2: erro})
     */
    public Bilhete entrada(int x, int z, boolean sincrona) {
        return entrada(x, z, sincrona, null);
    }

    /**
     * Como {@link #entrada(int, int, boolean)}, com o {@code Runnable} do pedido assincrono (null no sincrono). Se o pedido
     * for entregue ao dreno, o {@code Runnable} fica no {@link Pedido}: {@link #cancelar(int, int, Object)} so larga o
     * pedido cujo {@code Runnable} e este mesmo objeto (passo 5, pendencia 36g).
     */
    public Bilhete entrada(int x, int z, boolean sincrona, Object runnable) {
        cont.somar(Contador.PEDIDOS);
        PilhaThread pt = portas.pilha();
        Bilhete b;
        try {
            portas.gancho(GanchoTeste.Ponto.DECIDIR, this, x, z);
            b = decidir(x, z, sincrona, pt);
        } catch (RuntimeException ex) {
            return seguirPorErro(ex, "entrada (" + x + ", " + z + ")");
        }
        if (b == ENTREGAR) {
            return entregarEEsperar(x, z, sincrona, runnable, pt);
        }
        if (b == PASSAR_GUARDA_TRAVA) {
            return voltar(x, z, sincrona, pt, Executa.TRAVA);
        }
        return b;
    }

    private Bilhete decidir(int x, int z, boolean sincrona, PilhaThread pt) {
        Thread eu = Thread.currentThread();
        Entrada e = reg.get(chave(x, z));
        boolean orfa = false;
        if (e != null && e.dono == eu) {
            Estado st = e.estado;
            boolean viva = !e.comFinally || pt.contem(e);
            if (st == Estado.CARREGANDO) {
                if (!viva) {
                    cont.somar(Contador.ANOMALIA_PILHA);
                } else if (!e.comFinally && pt.semCarga()) {
                    cont.somar(Contador.ORFA_PROVAVEL);
                    orfa = true;
                } else {
                    return aninhado(e, x, z, "no involucro", pt);
                }
                // trocavel: registrar() a troca pela nova
            } else if (st == Estado.PEDIDO) {
                if (viva) {
                    cont.somar(Contador.MESMO_PEDIDO);
                    cont.somar(Executa.MESMO_PEDIDO);
                    return Bilhete.executar(Executa.MESMO_PEDIDO, null);
                }
                cont.somar(Contador.ANOMALIA_PILHA);
            }
            // PRONTO ou DESCARREGANDO da propria thread: pedido novo; registrar() troca
        }
        Executa quem = portas.quemExecuta(this, pt);
        if (orfa && (quem == null || quem == Executa.TRAVA)) {
            // A orfa provavel pode ser um aninhado verdadeiro (mod chamando originalLoadChunk direto, a geracao pede o mesmo
            // chunk: a pilha fica vazia, nao ha como distinguir). O aninhado nunca espera (I5, §3.4): carrega aqui, sem
            // entregar e sem a guarda do B (nao houve espera), e troca a entrada (§3.4).
            quem = Executa.ORFA_PROVAVEL;
        }
        if (quem == null) {
            return ENTREGAR;
        }
        if (quem == Executa.TRAVA) {
            return PASSAR_GUARDA_TRAVA;
        }
        return executarAqui(x, z, sincrona, pt, quem);
    }

    /**
     * A carga roda nesta thread: conta, ve cruzado, registra "pedido" se sincrona e ninguem mais tem X. No cruzado, poe
     * uma marca de cruzado na pilha da thread (tirada pela {@link #saida} do mesmo bilhete), para o comeco do corpo deste
     * pedido nao contar o cruzado de novo (um CRUZADO por pedido).
     */
    private Bilhete executarAqui(int x, int z, boolean sincrona, PilhaThread pt, Executa quem) {
        long k = chave(x, z);
        Thread eu = Thread.currentThread();
        cont.somar(quem);
        if (quem == Executa.CONTAR) {
            amostras.registrar(Amostras.Tipo.FORA_DA_PRINCIPAL, x, z);
        }
        Entrada e = reg.get(k);
        if (e != null && e.dono != eu && (e.estado == Estado.PEDIDO || e.estado == Estado.CARREGANDO)) {
            return cruzadoNoInvolucro(x, z, k, pt, quem);
        }
        if (!sincrona) {
            return Bilhete.executar(quem, null);
        }
        String por = pt.emNomeDe != null ? pt.emNomeDe.quem.getName() : eu.getName();
        Entrada nova = new Entrada(k, x, z, eu, true, por, Estado.PEDIDO);
        if (!publicar(k, nova)) {
            return cruzadoNoInvolucro(x, z, k, pt, quem);
        }
        pt.empilhar(nova);
        return Bilhete.executar(quem, nova);
    }

    /**
     * Poe {@code nova} no registro. Troca entrada da propria thread (velha: orfa, anomalia, pronto, descarregando) e
     * entrada "descarregando" de outra; com carga de outra thread em transito, nao poe (cruzado; quem chamou conta).
     * True = posta.
     */
    private boolean publicar(long k, Entrada nova) {
        for (;;) {
            Entrada atual = reg.putIfAbsent(k, nova);
            if (atual == null) {
                return true;
            }
            if (atual.dono == nova.dono || atual.estado == Estado.DESCARREGANDO) {
                if (atual.dono != nova.dono) {
                    cont.somar(Contador.CARGA_DURANTE_DESCARGA);
                }
                if (reg.replace(k, atual, nova)) {
                    return true;
                }
                continue;
            }
            return false;
        }
    }

    /** Cruzado visto no involucro: conta (uma vez por pedido) e marca a pilha da thread ate a saida deste bilhete. */
    private Bilhete cruzadoNoInvolucro(int x, int z, long k, PilhaThread pt, Executa quem) {
        cruzado(x, z);
        Thread eu = Thread.currentThread();
        Entrada marca = new Entrada(k, x, z, eu, true, eu.getName(), Estado.PEDIDO, this, true);
        pt.empilhar(marca);
        return Bilhete.executar(quem, marca);
    }

    /** Cruzado visto no comeco do corpo: so conta se o involucro deste mesmo pedido ainda nao contou. */
    private void cruzadoNoCorpo(int x, int z, long k, PilhaThread pt) {
        if (!pt.temMarcaCruzado(this, k)) {
            cruzado(x, z);
        }
    }

    private void cruzado(int x, int z) {
        cont.somar(Contador.CRUZADO);
        amostras.registrar(Amostras.Tipo.CRUZADO, x, z);
    }

    /**
     * Pedido aninhado contra {@code e} (da propria thread, "carregando"). Nunca espera. {@code ptDoInvolucro} != null
     * quando vem de {@link #entrada}: se o pedido segue como hoje, poe uma marca na pilha da thread (tirada pela
     * {@link #saida} do mesmo bilhete), para o comeco do corpo deste pedido nao o contar de novo.
     */
    private Bilhete aninhado(Entrada e, int x, int z, String onde, PilhaThread ptDoInvolucro) {
        cont.somar(Executa.ANINHADO);
        if (!e.comFinally) {
            cont.somar(Contador.ANINHADO_SEM_FINALLY);
            return seguirAninhado(e, ptDoInvolucro);
        }
        cont.somar(Contador.ANINHADO);
        amostras.registrar(Amostras.Tipo.ANINHADO, x, z);
        if (modo.get() != Modo.CORRIGIR) {
            return seguirAninhado(e, ptDoInvolucro);
        }
        Parametros p = params;
        Object o = e.objeto;
        if (o != null) {
            if (p.aninhadoEtapa2Devolver() || !e.objetoPermiteErro) {
                cont.somar(Contador.DEVOLVIDO_EM_CONSTRUCAO);
                return Bilhete.devolver(o);
            }
            throw lancarAninhado(e, x, z, onde + ", na etapa 2");
        }
        if (p.aninhadoGeracaoErro()) {
            throw lancarAninhado(e, x, z, onde + ", na geracao");
        }
        return seguirAninhado(e, ptDoInvolucro);
    }

    private Bilhete seguirAninhado(Entrada e, PilhaThread ptDoInvolucro) {
        if (ptDoInvolucro == null) {
            return Bilhete.executar(Executa.ANINHADO, null);
        }
        Entrada marca = new Entrada(e.chave, e.x, e.z, e.dono, true, e.dono.getName(), Estado.CARREGANDO, this, false);
        ptDoInvolucro.empilhar(marca);
        return Bilhete.executar(Executa.ANINHADO, marca);
    }

    private ErroAninhado lancarAninhado(Entrada e, int x, int z, String onde) {
        e.erroAninhado = true;
        cont.somar(Contador.ERRO_ANINHADO_LANCADO);
        return new ErroAninhado(x, z, onde);
    }

    /**
     * Fim do involucro: no {@code finally}, na mesma thread que recebeu o bilhete (de {@link #entrada} ou de
     * {@link #comecoCorpo}). Tira a entrada da pilha da thread e do registro, SO se ainda for a dela (remocao
     * condicional). Bilhete sem entrada: nao faz nada. Nunca lanca.
     */
    public void saida(Bilhete b) {
        Entrada e = b == null ? null : b.entrada();
        if (e == null) {
            return;
        }
        try {
            PilhaThread pt = portas.pilha();
            Entrada doCorpo = e.doCorpo;
            if (doCorpo != null) {
                // marca de cruzado com a entrada que o corpo ORIGINAL criou debaixo dela (corpo()): este e o finally dela
                e.doCorpo = null;
                if (!pt.desempilhar(doCorpo)) {
                    cont.somar(Contador.ANOMALIA_ORDEM);
                }
                reg.remove(doCorpo.chave, doCorpo);
            }
            if (!pt.desempilhar(e)) {
                cont.somar(Contador.ANOMALIA_ORDEM);
            }
            if (!e.marca()) {
                reg.remove(e.chave, e);
            }
        } catch (RuntimeException ex) {
            erroNosso(ex, "saida (" + e.x + ", " + e.z + ")");
        }
    }

    // =====================================================================================================================
    // Espera da thread de fora pela principal (§3.3)
    // =====================================================================================================================

    private Bilhete entregarEEsperar(int x, int z, boolean sincrona, Object runnable, PilhaThread pt) {
        Thread eu = Thread.currentThread();
        Pedido p = new Pedido(x, z, eu, sincrona, runnable);
        long t0 = System.nanoTime();
        fila.offer(p);
        cont.somar(Contador.ENTREGUES);
        portas.gancho(GanchoTeste.Ponto.ENFILEIROU, this, x, z);
        // A bandeira de parada ou o rebaixamento podem ter vindo entre a decisao e o enfileirar: quem varreu a fila antes
        // do offer nao viu este pedido. Reler depois do offer fecha a janela (ver Portas.levantarParada).
        if (portas.paradaEmCurso()) {
            if (p.tirarDaFila(Pedido.DESISTIU_PARADA)) {
                cont.somar(Contador.ACORDADOS_PARADA);
            }
        } else if (modo.get() == Modo.CONTAR) {
            if (p.tirarDaFila(Pedido.DESISTIU_REBAIXOU)) {
                cont.somar(Contador.ACORDADOS_REBAIXAMENTO);
            }
        }
        Parametros par = params;
        long fatia = TimeUnit.MILLISECONDS.toNanos(par.avisoEsperaMs());
        long prazo = TimeUnit.MILLISECONDS.toNanos(par.prazoMs());
        long proximaFatia = t0 + fatia;
        boolean interrompido = false;
        int st;
        for (;;) {
            st = p.estado();
            if (st != Pedido.NA_FILA && st != Pedido.EM_EXECUCAO) {
                break;
            }
            long agora = System.nanoTime();
            if (st == Pedido.NA_FILA && agora - t0 >= prazo) {
                portas.gancho(GanchoTeste.Ponto.VAI_DESISTIR, this, x, z);
                if (p.tirarDaFila(Pedido.DESISTIU_PRAZO)) {
                    st = Pedido.DESISTIU_PRAZO;
                    portas.gancho(GanchoTeste.Ponto.DESISTIU, this, x, z);
                    break;
                }
                continue; // perdeu a troca: a principal pegou (ou outro motivo); reler
            }
            if (agora - proximaFatia >= 0) {
                fatiaVencida(p, agora - t0);
                proximaFatia = agora + fatia;
                continue;
            }
            long ate = proximaFatia - agora;
            if (st == Pedido.NA_FILA) {
                ate = Math.min(ate, t0 + prazo - agora);
            }
            try {
                p.esperar(Math.max(ate, 1L));
            } catch (InterruptedException ie) {
                interrompido = true; // a carga de hoje nao e interrompivel: guarda a marca e segue esperando
            }
        }
        if (interrompido) {
            eu.interrupt();
        }
        cont.espera(System.nanoTime() - t0);
        if (st != Pedido.PRONTO) {
            fila.remove(p);
        }
        switch (st) {
            case Pedido.PRONTO: {
                cont.somar(Executa.ENTREGUE); // um por carga entregue que a principal executou, inclusive a que lancou
                Throwable erro = p.erro();
                if (erro != null) {
                    throw PortaMundo.<RuntimeException>relancar(erro);
                }
                return Bilhete.entregue(p.resultado());
            }
            case Pedido.CANCELADO:
                cont.somar(Executa.CANCELADO);
                return Bilhete.cancelado();
            case Pedido.DESISTIU_PRAZO: {
                cont.somar(Contador.PRAZO_VENCIDO);
                amostras.registrar(Amostras.Tipo.PRAZO_VENCIDO, x, z);
                pt.emRecuo = true;
                pt.recuoAte = portas.relogio().nanos() + TimeUnit.MILLISECONDS.toNanos(par.recuoMs());
                avisar("porta (" + nome + "): prazo de " + par.prazoMs() + " ms vencido antes de a principal comecar o chunk ("
                        + x + ", " + z + "); a thread " + eu.getName() + " carrega ela mesma pela guarda do B e fica em recuo por "
                        + par.recuoMs() + " ms", null);
                return voltar(x, z, sincrona, pt, Executa.VOLTA_PRAZO);
            }
            case Pedido.DESISTIU_PARADA:
                return voltar(x, z, sincrona, pt, Executa.VOLTA_PARADA);
            default:
                return voltar(x, z, sincrona, pt, Executa.VOLTA_REBAIXOU);
        }
    }

    /**
     * Volta ao "carrega ela mesma": SEMPRE passa de novo pela guarda do B antes (§3.3), sem trava nossa. O bilhete sai
     * SEMPRE com "releia o mapa" ({@link Bilhete#releiaMapa()}): a thread esperou (fila, portao do B) e o "nao esta no
     * mapa" que o involucro leu antes de {@link #entrada} pode ter ficado velho. A releitura e do involucro, depois deste
     * retorno. Uma carga de X que acabou antes e vista pela releitura; uma que comeca depois ve a entrada desta thread
     * (sincrona sem cruzado) e e cruzado (conta; §3.5); no assincrono e no cruzado ela carrega de novo, como hoje.
     */
    private Bilhete voltar(int x, int z, boolean sincrona, PilhaThread pt, Executa motivo) {
        cont.somar(Contador.VOLTAS_PELA_GUARDA);
        portas.gancho(GanchoTeste.Ponto.VAI_VOLTAR, this, x, z);
        guarda.passar();
        Bilhete b;
        try {
            b = executarAqui(x, z, sincrona, pt, motivo);
        } catch (RuntimeException ex) {
            b = seguirPorErro(ex, "volta (" + x + ", " + z + ")");
        }
        return b.comReleitura();
    }

    private void fatiaVencida(Pedido p, long decorridoNanos) {
        try {
            cont.somar(Contador.FATIAS_VENCIDAS);
            Thread principal = portas.quem().threadPrincipal();
            boolean trava = principal != null && portas.trava().principalPresaPor(p.quem);
            if (trava) {
                cont.somar(Contador.TRAVA_PROVAVEL);
            }
            StringBuilder sb = new StringBuilder();
            sb.append("porta (").append(nome).append("): ").append(trava ? "TRAVA PROVAVEL: a principal esta presa numa trava desta thread; " : "")
                    .append("a thread ").append(p.quem.getName()).append(" espera a principal carregar o chunk (")
                    .append(p.x).append(", ").append(p.z).append(") ha ").append(decorridoNanos / 1_000_000L)
                    .append(" ms (pedido ").append(p.estado() == Pedido.EM_EXECUCAO ? "em execucao" : "na fila").append(")");
            pilha(sb, p.quem);
            if (principal != null) {
                pilha(sb, principal);
            }
            avisar(sb.toString(), null);
        } catch (RuntimeException ex) {
            erroNosso(ex, "fatia vencida");
        }
    }

    private static void pilha(StringBuilder sb, Thread t) {
        sb.append("\n  pilha de ").append(t.getName()).append(" (").append(t.getState()).append("):");
        for (StackTraceElement q : t.getStackTrace()) {
            sb.append("\n    at ").append(q);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T relancar(Throwable t) throws T {
        throw (T) t;
    }

    // =====================================================================================================================
    // Dreno (so a principal, com a fase do B fechada)
    // =====================================================================================================================

    /**
     * Executa a fila do mundo. So a principal, nos pontos fixos do tick, com a fase do B fechada (o nucleo nao confere a
     * fase: e pre-condicao do gancho do passo 6). Para cada pedido: troca atomica NA_FILA -> EM_EXECUCAO; se venceu, chama
     * {@link CargaNaPrincipal#carregar} (sem trava nossa), guarda o resultado ou o erro e acorda quem pediu; se perdeu
     * (desistiu, cancelado), pula. Fora da principal: nao faz nada.
     * <p>
     * <b>Tem fim proprio:</b> tira da fila no maximo N pedidos, N = o tamanho da fila no comeco do dreno (os ja desistidos
     * contam e sao pulados). Quem chega durante o dreno espera o proximo ponto de dreno, com o prazo correndo. Sem isso, threads
     * de fora pedindo em laco (cada uma acorda e enfileira o proximo antes de a principal acabar a fila) prendem a principal
     * no dreno enquanto pedirem: o tick para.
     *
     * @return quantos pedidos executou
     */
    public int drenar() {
        if (!portas.quem().principal()) {
            cont.somar(Contador.DRENO_FORA_DA_PRINCIPAL);
            return 0;
        }
        PilhaThread pt = portas.pilha();
        int n = 0;
        int limite = fila.size(); // O(tamanho); a fila tem no maximo um pedido por thread de fora
        for (int i = 0; i < limite; i++) {
            Pedido p = fila.poll();
            if (p == null) {
                break;
            }
            if (!p.pegar()) {
                continue;
            }
            // Daqui ate concluir(), tudo num try/finally: quem espera um pedido EM_EXECUCAO nao tem prazo, entao o pedido
            // pego tem de ser concluido sempre, ate se o gancho de teste ou os contadores lancarem.
            Pedido antes = pt.emNomeDe;
            Object r = null;
            Throwable erro = null;
            try {
                portas.gancho(GanchoTeste.Ponto.PEGOU, this, p.x, p.z);
                pt.emNomeDe = p;
                r = carga.carregar(p.x, p.z);
            } catch (Throwable t) {
                erro = t;
                cont.somar(Contador.ERRO_NA_CARGA_DRENADA);
            } finally {
                pt.emNomeDe = antes;
                try {
                    cont.somar(Contador.DRENADOS);
                    portas.gancho(GanchoTeste.Ponto.CONCLUIU, this, p.x, p.z);
                } finally {
                    p.concluir(r, erro);
                }
            }
            n++;
        }
        return n;
    }

    /**
     * Cancela os pedidos ASSINCRONOS de (x, z) ainda NA_FILA cujo {@code Runnable} e {@code runnable} (identidade), como
     * {@code dropQueuedChunkLoad(world, x, z, runnable)}: o fork so tira da tarefa o {@code Runnable} informado
     * ({@code ChunkIOExecutor.java:20-22}, {@code AsynchronousExecutor.drop} 266-282), nunca o de outro pedido da mesma
     * coordenada. Pedido sincrono nunca e cancelado (quem pediu precisa do chunk; hoje a carga sincrona nao tem como ser
     * largada). Pedido EM_EXECUCAO nao e cancelado. Qualquer thread. A thread que esperava recebe CANCELADO. {@code runnable}
     * null casa so com pedido assincrono registrado sem {@code Runnable} (forma usada pelos testes do nucleo).
     *
     * @return quantos cancelou
     */
    public int cancelar(int x, int z, Object runnable) {
        int n = 0;
        for (Pedido p : fila) {
            if (!p.sincrona && p.x == x && p.z == z && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {
                cont.somar(Contador.CANCELADOS);
                fila.remove(p);
                n++;
            }
        }
        return n;
    }

    /** {@link #cancelar(int, int, Object)} com {@code runnable} null (pedido assincrono sem {@code Runnable}). */
    public int cancelar(int x, int z) {
        return cancelar(x, z, null);
    }

    /**
     * Parada ou rebaixamento: acorda os pedidos NA_FILA deste mundo. Pre-condicao: quem chama JA escreveu a bandeira ou o
     * modo (campo volatil); a thread de fora enfileira antes de reler. Assim um pedido que entra depois desta varredura ve o
     * valor novo e se acorda sozinho (ver {@link #entregarEEsperar}).
     */
    void acordarFila(int motivo, Contador c) {
        for (Pedido p : fila) {
            if (p.tirarDaFila(motivo)) {
                cont.somar(c);
            }
        }
        portas.gancho(GanchoTeste.Ponto.VARREU_FILA, this, 0, 0);
    }

    // =====================================================================================================================
    // Corpo da carga (comeco, objeto montado, "vai publicar", "pronto") e saida do mapa
    // =====================================================================================================================

    /**
     * Comeco do corpo da carga de (x, z), na thread que carrega. Se o bilhete devolvido {@link Bilhete#temEntrada()}
     * (so ETAPA2 e CW, que tem forma livre), ele vai a {@link #saida} no {@code finally} de quem chamou.
     * <ul>
     * <li>X "pedido" da propria thread: o mesmo pedido continuando, X passa a "carregando" (guarda {@code objeto}).</li>
     * <li>X "carregando" da propria thread: aninhado (como em {@link #entrada}).</li>
     * <li>X de outra thread em transito: cruzado, conta, o corpo segue.</li>
     * <li>Sem entrada: cria "carregando" (ETAPA2 e CW com finally e bilhete com entrada; ORIGINAL "sem finally", salvo
     * debaixo da marca de cruzado do involucro deste mesmo pedido: ai "com finally", tirada pela saida da marca).</li>
     * </ul>
     *
     * @param objeto o chunk em construcao (ETAPA2: o parametro de callStage2), ou null
     * @throws ErroAninhado como em {@link #entrada}
     */
    public Bilhete comecoCorpo(int x, int z, Object objeto, Lugar lugar) {
        PilhaThread pt = portas.pilha();
        try {
            return corpo(x, z, objeto, lugar, pt);
        } catch (RuntimeException ex) {
            return seguirPorErro(ex, "comeco do corpo (" + x + ", " + z + ")");
        }
    }

    private Bilhete corpo(int x, int z, Object objeto, Lugar lugar, PilhaThread pt) {
        long k = chave(x, z);
        Thread eu = Thread.currentThread();
        Entrada e = reg.get(k);
        if (e != null && e.dono == eu) {
            boolean viva = !e.comFinally || pt.contem(e);
            if (e.estado == Estado.PEDIDO && viva) {
                if (objeto != null) {
                    e.objetoPermiteErro = lugar == Lugar.ETAPA2;
                    e.objeto = objeto;
                }
                e.estado = Estado.CARREGANDO;
                return Bilhete.executar(Executa.CORPO, null);
            }
            if (e.estado == Estado.CARREGANDO && viva) {
                if (pt.temMarcaAninhado(this, k)) {
                    return Bilhete.executar(Executa.CORPO, null); // o mesmo pedido aninhado seguindo como hoje: ja contado
                }
                return aninhado(e, x, z, "no comeco do corpo (" + lugar + ")", null);
            }
            if (!viva) {
                cont.somar(Contador.ANOMALIA_PILHA);
            }
            // trocavel (anomalia, pronto, descarregando da propria thread)
        } else if (e != null && (e.estado == Estado.PEDIDO || e.estado == Estado.CARREGANDO)) {
            cruzadoNoCorpo(x, z, k, pt);
            return Bilhete.executar(Executa.CORPO, null);
        }
        boolean comFinally = lugar != Lugar.ORIGINAL;
        Entrada marcaCruzado = null;
        if (!comFinally) {
            // originalLoadChunk dentro do involucro de um pedido cruzado cuja outra carga ja acabou: o finally existe, e o do
            // involucro. A entrada vai "com finally", presa a marca, e a saida da marca a tira (senao um aninhado verdadeiro
            // contra ela viraria orfa provavel: I5).
            marcaCruzado = pt.marcaCruzado(this, k);
            comFinally = marcaCruzado != null;
            if (!comFinally && !portas.quem().principal()) {
                cont.somar(Contador.ORIGINAL_DIRETO_FORA_DA_PRINCIPAL);
                amostras.registrar(Amostras.Tipo.FORA_DA_PRINCIPAL, x, z);
            }
        }
        String por = pt.emNomeDe != null ? pt.emNomeDe.quem.getName() : eu.getName();
        Entrada nova = new Entrada(k, x, z, eu, comFinally, por, Estado.CARREGANDO);
        if (objeto != null) {
            nova.objetoPermiteErro = lugar == Lugar.ETAPA2;
            nova.objeto = objeto;
        }
        if (!publicar(k, nova)) {
            cruzadoNoCorpo(x, z, k, pt);
            return Bilhete.executar(Executa.CORPO, null);
        }
        if (marcaCruzado != null) {
            if (marcaCruzado.doCorpo != null) {
                pt.desempilhar(marcaCruzado.doCorpo); // a anterior foi trocada por esta (publicar): nao fica na pilha
            }
            marcaCruzado.doCorpo = nova;
            pt.empilhar(nova);
            return Bilhete.executar(Executa.CORPO, null);
        }
        if (comFinally) {
            pt.empilhar(nova);
            return Bilhete.executar(Executa.CORPO, nova);
        }
        return Bilhete.executar(Executa.CORPO, null);
    }

    /**
     * O ACL acabou de montar o objeto do chunk (gancho em {@code ACL.loadChunk} depois de ACL:91, caminho
     * {@code safeLoadChunk}): guarda-o na entrada "carregando" da propria thread, para a opcao (a) do aninhado. Nessa
     * entrada a opcao (b) fica proibida (§3.4). Sem entrada da propria thread: nao faz nada.
     * <p>
     * {@code objeto == null} LIMPA o objeto guardado. O gancho do passo 5 tem de chamar assim quando a leitura falha depois
     * de o ACL montar o objeto ({@code safeLoadChunk} devolve null, CPS:375) e a geracao vai comecar: senao um aninhado na
     * geracao receberia DEVOLVER do objeto descartado (o que fosse escrito nele sumiria) em vez do erro da opcao (b).
     */
    public void objetoMontado(int x, int z, Object objeto) {
        try {
            Entrada e = reg.get(chave(x, z));
            if (e != null && e.dono == Thread.currentThread() && e.estado == Estado.CARREGANDO) {
                e.objetoPermiteErro = false;
                e.objeto = objeto;
            }
        } catch (RuntimeException ex) {
            erroNosso(ex, "objeto montado (" + x + ", " + z + ")");
        }
    }

    /**
     * "Vai publicar": logo antes de pôr (x, z) no mapa, na thread que carrega. Se a entrada da propria thread tem a marca
     * "erro aninhado", alguem engoliu o {@link ErroAninhado}: lanca de novo, antes de publicar. {@code ocupadaPorOutro}
     * (o gancho ve no mapa) so conta, com pilha (recusar e do passo 7).
     *
     * @throws ErroAninhado se a marca esta posta
     */
    public void vaiPublicar(int x, int z, boolean ocupadaPorOutro) {
        Entrada e = reg.get(chave(x, z));
        if (e != null && e.dono == Thread.currentThread() && e.erroAninhado) {
            cont.somar(Contador.ERRO_ANINHADO_ENGOLIDO);
            throw new ErroAninhado(x, z, "chegou ao \"vai publicar\" com a marca (o primeiro erro foi engolido)");
        }
        if (e == null || e.dono != Thread.currentThread()) {
            cont.somar(Contador.SEM_ENTRADA);
        }
        if (ocupadaPorOutro) {
            cont.somar(Contador.PUBLICACAO_POR_CIMA);
            amostras.registrar(Amostras.Tipo.PUBLICACAO_POR_CIMA, x, z);
        }
    }

    /**
     * "Pronto": (x, z) ja esta no mapa. Na thread que carrega. A entrada da propria thread passa a PRONTO; se e "sem
     * finally", sai do registro aqui (remocao condicional). Sem entrada da propria thread: so conta.
     */
    public void pronto(int x, int z) {
        try {
            long k = chave(x, z);
            Entrada e = reg.get(k);
            if (e == null || e.dono != Thread.currentThread()) {
                cont.somar(Contador.SEM_ENTRADA);
                return;
            }
            e.estado = Estado.PRONTO;
            if (!e.comFinally) {
                reg.remove(k, e);
            }
        } catch (RuntimeException ex) {
            erroNosso(ex, "pronto (" + x + ", " + z + ")");
        }
    }

    /** Saida do mapa (Q4a, so registro): "descarregando" antes de {@code onChunkUnload}. Nao mexe em carga em transito. */
    public void descarregando(int x, int z) {
        try {
            long k = chave(x, z);
            Thread eu = Thread.currentThread();
            Entrada nova = new Entrada(k, x, z, eu, false, eu.getName(), Estado.DESCARREGANDO);
            Entrada atual = reg.putIfAbsent(k, nova);
            if (atual != null && !(atual.dono == eu && atual.estado == Estado.DESCARREGANDO)) {
                cont.somar(Contador.CARGA_DURANTE_DESCARGA);
            }
        } catch (RuntimeException ex) {
            erroNosso(ex, "descarregando (" + x + ", " + z + ")");
        }
    }

    /** "Fora": tira a entrada "descarregando" da propria thread (descarga feita, ou cancelada/mantida). */
    public void fora(int x, int z) {
        try {
            long k = chave(x, z);
            Entrada e = reg.get(k);
            if (e != null && e.dono == Thread.currentThread() && e.estado == Estado.DESCARREGANDO) {
                reg.remove(k, e);
            }
        } catch (RuntimeException ex) {
            erroNosso(ex, "fora (" + x + ", " + z + ")");
        }
    }

    /** Fim do tick (principal): conta as entradas "sem finally" que sobraram (so conta, nao tira; §4). */
    public int fimDoTick() {
        int n = 0;
        for (Entrada e : reg.values()) {
            if (!e.comFinally && e.estado != Estado.DESCARREGANDO) {
                n++;
            }
        }
        if (n > 0) {
            cont.somar(Contador.SEM_FINALLY_RESTANTES, n);
        }
        return n;
    }

    // =====================================================================================================================
    // Modo, erros do nosso codigo, leitura
    // =====================================================================================================================

    /**
     * Rebaixa o modo (comando, ou 3 erros do nosso codigo). So para igual ou mais seguro (corrigir -> principal ->
     * contar); pedido de subir e recusado (false). Indo para contar, os pedidos ainda NA_FILA acordam e voltam pela
     * guarda do B; os EM_EXECUCAO terminam na principal. Qualquer thread.
     */
    public boolean rebaixar(Modo novo, String motivo) {
        for (;;) {
            Modo atual = modo.get();
            if (!atual.podeIrPara(novo)) {
                return false;
            }
            if (atual == novo) {
                return true;
            }
            if (modo.compareAndSet(atual, novo)) {
                break;
            }
        }
        motivoModo = motivo == null ? "" : motivo;
        cont.somar(Contador.REBAIXAMENTOS);
        avisar("porta (" + nome + "): modo rebaixado para " + novo.name().toLowerCase() + " (" + motivoModo + ")", null);
        if (novo == Modo.CONTAR) {
            acordarFila(Pedido.DESISTIU_REBAIXOU, Contador.ACORDADOS_REBAIXAMENTO);
        }
        return true;
    }

    /** Erro do nosso codigo numa decisao: o pedido segue o caminho de hoje, sem registro. */
    private Bilhete seguirPorErro(RuntimeException ex, String onde) {
        cont.somar(Executa.ERRO_NOSSO);
        erroNosso(ex, onde);
        return Bilhete.executar(Executa.ERRO_NOSSO, null);
    }

    /** Erro do nosso codigo (§10): conta, avisa; o 3o em 1 minuto rebaixa o mundo para contar (ate o proximo boot). */
    void erroNosso(Throwable ex, String onde) {
        cont.somar(Contador.ERRO_NOSSO);
        avisar("porta (" + nome + "): erro do nosso codigo em " + onde + "; o pedido segue o caminho de hoje", ex);
        long agora = portas.relogio().nanos();
        long i = errosVistos.getAndIncrement();
        errosNanos.set((int) (i % ERROS_PARA_REBAIXAR), agora);
        if (i >= ERROS_PARA_REBAIXAR - 1) {
            long maisVelho = errosNanos.get((int) ((i - (ERROS_PARA_REBAIXAR - 1)) % ERROS_PARA_REBAIXAR));
            if (agora - maisVelho <= JANELA_ERROS_NANOS) {
                rebaixar(Modo.CONTAR, ERROS_PARA_REBAIXAR + " erros do nosso codigo em 1 minuto");
            }
        }
    }

    private void avisar(String texto, Throwable erro) {
        try {
            portas.diario().aviso(texto, erro);
        } catch (RuntimeException ignorado) {
            // o log falhou: nada a fazer (nao pode derrubar o pedido)
        }
    }

    /** Modo efetivo (leitura volatil). */
    public Modo modo() {
        return modo.get();
    }

    /** Motivo do ultimo rebaixamento ("" se nenhum). */
    public String motivoModo() {
        return motivoModo;
    }

    /** Parametros atuais. */
    public Parametros parametros() {
        return params;
    }

    /** Contadores do mundo. */
    public Contadores contadores() {
        return cont;
    }

    /** Amostras de pilha do mundo. */
    public Amostras amostras() {
        return amostras;
    }

    /** Pedidos na fila do dreno agora (inclui os que ja desistiram e ainda nao sairam; O(n)). */
    public int tamanhoFila() {
        return fila.size();
    }

    /** Entradas no registro agora (O(1) aproximado). */
    public int tamanhoRegistro() {
        return reg.size();
    }

    /** A entrada de (x, z), ou null ({@code hoshie porta quem}). */
    public Entrada entradaDe(int x, int z) {
        return reg.get(chave(x, z));
    }

    /** Foto das entradas (para estado e testes). */
    public List<Entrada> entradas() {
        return new ArrayList<>(reg.values());
    }

    /** Tamanho da pilha de entradas da thread atual (testes: "fora de qualquer corpo" = 0). */
    public int pilhaDaThreadAtual() {
        return portas.pilha().tamanho();
    }
}
