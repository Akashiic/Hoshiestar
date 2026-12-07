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
 * O "jogo" que o dreno chama: carrega o chunk (x, z) do mundo, na thread principal, pelo caminho normal (no adaptador
 * real, {@code CPS.loadChunk(x, z)}, que passa pelo involucro da porta como pedido da principal). Chamado so por
 * {@link PortaMundo#drenar()}, sem nenhuma trava da porta segurada. O que devolve vai para a thread que pediu; o que lanca
 * tambem (relancado nela).
 */
public interface CargaNaPrincipal {

    /** Carrega (x, z) na thread atual (a principal) e devolve o objeto do chunk. */
    Object carregar(int x, int z);
}
