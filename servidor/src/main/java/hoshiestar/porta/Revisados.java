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

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * O que foi revisado e liberado para os modos {@code principal} e {@code corrigir} (Degrau C, passo 3: so o mecanismo; as
 * listas nascem vazias de proposito e sao preenchidas depois). Enquanto estiverem vazias o boot recusa esses dois modos e a
 * porta fica em {@code contar} (ver {@link Recusas}).
 */
public final class Revisados {

    private Revisados() {
    }

    /**
     * Injecoes (ganchos nos metodos tocados) que EXIGEM veredito do passo 1 para os modos fortes. Vazia ate o passo 5, que
     * lista cada injecao.
     */
    public static final java.util.List<String> INJECOES_EXIGIDAS = Collections.emptyList();

    /** Vereditos do passo 1 (injecao -&gt; veredito). Vazio = nenhum veredito: os modos fortes sao recusados. Preenchido pelo passo 5. */
    public static final Map<String, String> VEREDITOS = Collections.emptyMap();

    /**
     * Jars de terceiros revisados: nome do jar (sem ".jar", minusculo) -&gt; SHA-256 aceitos (hex minusculo). Vazia ate o
     * passo 5. Jar encontrado com SHA-256 diferente de todos os aceitos recusa os modos fortes.
     */
    public static final Map<String, Set<String>> TERCEIROS = Collections.emptyMap();
}
