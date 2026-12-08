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

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pedido de carga entregue ao dreno por uma thread de fora (docs/13 §3.3).
 * <p>
 * <b>Posse atomica:</b> o estado sai de {@link #NA_FILA} uma vez so, por comparacao atomica, para um de:
 * {@link #EM_EXECUCAO} (a principal pegou, {@link #pegar()}), {@link #DESISTIU_PRAZO} (a propria thread, prazo vencido),
 * {@link #DESISTIU_PARADA} (bandeira de parada), {@link #DESISTIU_REBAIXOU} (modo rebaixado para contar) ou
 * {@link #CANCELADO}. Quem vence a troca e o unico que age; os outros desistem. De {@link #EM_EXECUCAO} so se vai a
 * {@link #PRONTO}, pela principal, depois de guardar o resultado ou o erro. A thread de fora e acordada uma vez (o
 * {@link CountDownLatch} cai quando o estado sai de NA_FILA para qualquer estado final, ou de EM_EXECUCAO para PRONTO).
 */
public final class Pedido {

    /** Na fila do dreno, ninguem pegou. */
    public static final int NA_FILA = 0;
    /** A principal pegou e esta executando. */
    public static final int EM_EXECUCAO = 1;
    /** A principal terminou (resultado ou erro guardado). */
    public static final int PRONTO = 2;
    /** A thread de fora desistiu: prazo vencido antes do comeco. */
    public static final int DESISTIU_PRAZO = 3;
    /** Acordado pela bandeira de parada antes do comeco. */
    public static final int DESISTIU_PARADA = 4;
    /** Acordado pelo rebaixamento do modo para contar antes do comeco. */
    public static final int DESISTIU_REBAIXOU = 5;
    /** Cancelado antes do comeco. */
    public static final int CANCELADO = 6;

    /** Coordenada pedida. */
    public final int x;
    /** Coordenada pedida. */
    public final int z;
    /** A thread que pediu (e espera). */
    public final Thread quem;
    /** Pedido sincrono (a thread precisa do chunk agora). So o assincrono pode ser cancelado ({@link PortaMundo#cancelar}). */
    public final boolean sincrona;
    /**
     * O {@code Runnable} do pedido assincrono (o que {@code dropQueuedChunkLoad} larga), comparado por identidade em
     * {@link PortaMundo#cancelar(int, int, Object)}; null no pedido sincrono e quando quem pediu nao o informou.
     */
    public final Object runnable;

    private final AtomicInteger estado = new AtomicInteger(NA_FILA);
    private final CountDownLatch fim = new CountDownLatch(1);
    private Object resultado;
    private Throwable erro;

    Pedido(int x, int z, Thread quem, boolean sincrona, Object runnable) {
        this.runnable = runnable;
        this.x = x;
        this.z = z;
        this.quem = quem;
        this.sincrona = sincrona;
    }

    /** Estado atual. */
    public int estado() {
        return estado.get();
    }

    /** Principal: NA_FILA -> EM_EXECUCAO. True = esta thread e a dona da execucao. */
    boolean pegar() {
        return estado.compareAndSet(NA_FILA, EM_EXECUCAO);
    }

    /** NA_FILA -> {@code motivo} (um dos DESISTIU_* ou CANCELADO); acorda quem espera. True = esta troca venceu. */
    boolean tirarDaFila(int motivo) {
        if (estado.compareAndSet(NA_FILA, motivo)) {
            fim.countDown();
            return true;
        }
        return false;
    }

    /**
     * Principal, depois de executar: guarda resultado e erro e passa a PRONTO. A escrita dos dois campos acontece antes
     * do {@code set} volatil e do {@code countDown}; quem ve PRONTO (ou passa do latch) ve os dois.
     */
    void concluir(Object resultado, Throwable erro) {
        this.resultado = resultado;
        this.erro = erro;
        estado.set(PRONTO);
        fim.countDown();
    }

    /** Espera ate {@code nanos}; true se o latch caiu. */
    boolean esperar(long nanos) throws InterruptedException {
        return fim.await(nanos, TimeUnit.NANOSECONDS);
    }

    /** Resultado (so depois de ver PRONTO). */
    Object resultado() {
        return resultado;
    }

    /** Erro da carga na principal (so depois de ver PRONTO), ou null. */
    Throwable erro() {
        return erro;
    }

    @Override
    public String toString() {
        return "pedido (" + x + ", " + z + ") de " + quem.getName() + " estado=" + estado.get();
    }
}
