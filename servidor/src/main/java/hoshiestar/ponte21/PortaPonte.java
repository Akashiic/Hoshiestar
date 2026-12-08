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
package hoshiestar.ponte21;

import java.util.List;

/**
 * A porta de carga de chunk vista pelo codigo em bytecode 52 (Degrau C, passo 5). Implementada por
 * {@code hoshiestar.j21.porta.PontePortaImpl} (bytecode 65, so JDK), carregada por nome e reflexao como a
 * {@link Sonda21}: nenhuma classe 65 aparece no bytecode 52. Nenhum metodo cita o Minecraft; o mundo do jogo e um
 * {@code Object} opaco. Cada metodo e uma chamada fina ao {@code PortaMundo} (contrato em
 * {@code servidor/src/docs/porta-nucleo.md}); quem chama e o involucro, na mesma thread, em {@code try/finally}.
 */
public interface PortaPonte {

    /** Boot (uma vez): entrega o jogo e cria o {@code Portas}. */
    void iniciar(JogoPorta jogo);

    /**
     * Cria a porta de um mundo ({@code modo}: "contar", "principal" ou "corrigir"). Devolve o handle do mundo (opaco).
     * {@code mundoDoJogo} e devolvido ao {@link JogoPorta} nas chamadas daquele mundo.
     */
    Object novoMundo(String nome, String modo, long avisoEsperaMs, long prazoMs, long recuoMs, boolean travaNaoEntrega,
            boolean aninhadoGeracaoErro, boolean aninhadoEtapa2Devolver, Object mundoDoJogo);

    /** Descarga de dimensao: tira o mundo da lista (acorda quem esperava). */
    boolean removerMundo(Object mundo);

    /** {@code PortaMundo.entrada}. {@code runnable} so no pedido assincrono (para o {@link #cancelar}). */
    Ticket entrada(Object mundo, int x, int z, boolean sincrona, Object runnable);

    /** {@code PortaMundo.comecoCorpo}; grava o bilhete do corpo em {@code t} (criado aqui se {@code t} for null). */
    Ticket corpo(Object mundo, Ticket t, int x, int z, Object objeto, int lugar);

    /** {@code PortaMundo.saida} do bilhete da entrada e do corpo (no {@code finally}). Nunca lanca. */
    void saida(Ticket t);

    void objetoMontado(Object mundo, int x, int z, Object objeto);

    void vaiPublicar(Object mundo, int x, int z, boolean ocupadaPorOutro);

    void pronto(Object mundo, int x, int z);

    void descarregando(Object mundo, int x, int z);

    void fora(Object mundo, int x, int z);

    /** {@code PortaMundo.cancelar(x, z, runnable)}: so o pedido assincrono cujo Runnable e este (identidade). */
    int cancelar(Object mundo, int x, int z, Object runnable);

    /** (x, z) esta registrado como "descarregando" neste mundo (por qualquer thread)? */
    boolean emDescarga(Object mundo, int x, int z);

    /** Linhas de {@code hoshie porta estado} por mundo (modo, registro, fila, contadores). */
    List<String> estado();

    /** Linhas de {@code hoshie porta pilhas [n]}: ate {@code n} amostras de pilha por tipo e mundo. */
    List<String> pilhas(int n);

    /** Linhas de {@code hoshie porta quem <x> <z>}: o registro de (x, z) em cada mundo. */
    List<String> quem(int x, int z);

    /** Valor de um contador do mundo pelo nome (minusculo, como em {@code estado}); -1 se nao existe. Para testes e ferramentas. */
    long contador(Object mundo, String nome);
}
