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
package hoshiestar.j21;

import hoshiestar.ponte21.Sonda21;

import java.util.ArrayList;
import java.util.List;

/**
 * Classe de prova do pacote Java 21 (bytecode 65; Degrau C, passo 4). Nao faz nada no servidor: so existe para provar,
 * no jar final, que o pacote {@code hoshiestar.j21} sai em bytecode 65, que a fachada 52 ({@link hoshiestar.ponte21.Ponte21})
 * a acha com o interruptor ligado e que ela usa API que so existe no Java 21 ({@code List.reversed()} e
 * {@code getFirst()}, da SequencedCollection: se o javac 8 ou um {@code --release} menor compilasse isto, falharia).
 * Nao cita o Minecraft (isso e do passo 5) e nao leva gancho de correcao ({@code ResolvedorDeGanchos} nao le classe 65).
 */
public final class Sonda implements Sonda21 {

    /** Precisa de construtor publico sem argumentos: a fachada cria por reflexao. */
    public Sonda() {
    }

    /** Devolve {versao do Java em execucao (feature), primeiro item da lista invertida (3), texto repetido}. */
    @Override
    public Object[] executar(Object argumento) {
        List<Integer> lista = new ArrayList<>(List.of(1, 2, 3));
        return new Object[] {Runtime.version().feature(), lista.reversed().getFirst(), "j21".repeat(2)};
    }
}
