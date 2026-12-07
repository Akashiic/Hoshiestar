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
 * "Segura trava?" (regra A10, decisao 59d; docs/13 §3.2 e §3.3). Implementacao real so com JDK: {@link TravaPorMX}.
 * Chamadas sem nenhuma trava da porta segurada; nao podem chamar a porta.
 */
public interface SeguraTrava {

    /**
     * A thread atual segura algum MONITOR ({@code synchronized})? So monitores: pedir tambem os sincronizadores faz a JVM
     * percorrer o heap (1,5 s por consulta com 3,2 GB, §3.2). Chamada so quando a thread iria entregar a carga e a chave
     * {@code porta.trava_nao_entrega} esta ligada (custo medido ~56-72 us por consulta, modelo).
     */
    boolean seguraMonitor();

    /**
     * So diagnostico (fatia vencida): a principal esta presa numa trava cujo dono e {@code t}? Verdadeiro = "trava
     * provavel" no log, com as duas pilhas. Nunca muda o fluxo.
     */
    boolean principalPresaPor(Thread t);
}
