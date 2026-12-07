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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Contadores de um mundo: um {@link LongAdder} por {@link Contador} e por {@link Executa}, mais a maior espera.
 * Sem trava; qualquer thread soma, qualquer thread le (a leitura e uma soma, nao uma foto atomica do conjunto).
 */
public final class Contadores {

    private final LongAdder[] gerais = novos(Contador.values().length);
    private final LongAdder[] porExecuta = novos(Executa.values().length);
    private final AtomicLong maiorEsperaNanos = new AtomicLong();

    private static LongAdder[] novos(int n) {
        LongAdder[] a = new LongAdder[n];
        for (int i = 0; i < n; i++) {
            a[i] = new LongAdder();
        }
        return a;
    }

    void somar(Contador c) {
        gerais[c.ordinal()].increment();
    }

    void somar(Contador c, long n) {
        gerais[c.ordinal()].add(n);
    }

    void somar(Executa e) {
        porExecuta[e.ordinal()].increment();
    }

    void espera(long nanos) {
        maiorEsperaNanos.accumulateAndGet(nanos, Math::max);
    }

    /** Valor atual do contador. */
    public long valor(Contador c) {
        return gerais[c.ordinal()].sum();
    }

    /** Quantas cargas tiveram este "quem executa". */
    public long executa(Executa e) {
        return porExecuta[e.ordinal()].sum();
    }

    /** Maior espera de uma thread de fora no dreno, em nanossegundos (do enfileirar ao fim). */
    public long maiorEsperaNanos() {
        return maiorEsperaNanos.get();
    }

    /** Foto em texto (nome -> valor), so os diferentes de zero, na ordem dos enums. Para o comando e os testes. */
    public Map<String, Long> foto() {
        Map<String, Long> m = new LinkedHashMap<>();
        for (Contador c : Contador.values()) {
            long v = valor(c);
            if (v != 0) {
                m.put(c.name().toLowerCase(), v);
            }
        }
        for (Executa e : Executa.values()) {
            long v = executa(e);
            if (v != 0) {
                m.put("executa." + e.name().toLowerCase(), v);
            }
        }
        long me = maiorEsperaNanos();
        if (me != 0) {
            m.put("maior_espera_ms", me / 1_000_000L);
        }
        return m;
    }
}
