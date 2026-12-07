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

/**
 * Estado de um chunk "em transito" no registro da porta (docs/13 §4, §17; Q6). O tipo tem os estados completos; o
 * Degrau C usa so {@link #PEDIDO}, {@link #CARREGANDO}, {@link #PRONTO} e {@link #DESCARREGANDO}. "Fora" e a ausencia de
 * entrada no registro (o chunk nao esta em transito: ou esta no mapa do jogo, ou nao esta carregado).
 */
public enum Estado {
    /** O involucro de forma livre registrou a carga sincrona; o corpo ainda nao comecou (§3.4). Nao conta como aninhado. */
    PEDIDO,
    /** O corpo comecou (callStage2 depois do teste de null, originalLoadChunk, ou o involucro de CW). Aninhado = este + mesmo dono. */
    CARREGANDO,
    /** Reservado (Q6, §17): sem uso no Degrau C. */
    LENDO,
    /** Reservado (Q6, §17): sem uso no Degrau C. */
    GERANDO_TERRENO,
    /** Reservado (Q6, §17): sem uso no Degrau C. */
    TERRENO,
    /** Reservado (Q6, §17): sem uso no Degrau C. */
    POPULANDO,
    /** Reservado (Q6, §17): sem uso no Degrau C. */
    POPULADO,
    /** Reservado (Q6, §17): sem uso no Degrau C. */
    COM_LUZ,
    /** O chunk ja foi posto no mapa ("pronto"); a entrada some no finally do involucro (ou ja no pronto, se "sem finally"). */
    PRONTO,
    /** Saida do mapa em curso (unloadQueuedChunks, Q4a): so registro, nao muda o fluxo. */
    DESCARREGANDO
}
