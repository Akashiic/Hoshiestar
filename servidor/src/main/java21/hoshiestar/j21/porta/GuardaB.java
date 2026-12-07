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
 * A guarda do Degrau B, vista pela porta (docs/13 §3.3). Toda volta ao "carrega ela mesma" (prazo vencido, bandeira de
 * parada, rebaixamento de modo, regra A10) passa de novo por aqui ANTES de a thread carregar.
 * <p>
 * Contrato: chamada pela thread que vai carregar, sem nenhuma trava da porta segurada. Pode bloquear (o portao do B
 * espera a fase acabar) e deve anotar o que a guarda real anota (a hora da escrita de fora, {@code GanchosAdiados}).
 * Nao pode chamar a porta de volta (ela nao marca "ja voltei"). O adaptador real e do passo 5/6; nos testes, falso.
 */
public interface GuardaB {

    /** Passa de novo pela guarda do B; volta quando a carga de fora pode rodar (fase do B fechada). */
    void passar();
}
