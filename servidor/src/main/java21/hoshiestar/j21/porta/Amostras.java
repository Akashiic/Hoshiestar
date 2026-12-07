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
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Amostras de pilha por tipo (aninhado, cruzado, publicacao por cima, carga fora da principal, prazo vencido), para o
 * {@code hoshie porta pilhas}. Guarda as {@value #POR_TIPO} ultimas de cada tipo, num anel sem trava. Amostragem: as
 * {@value #PRIMEIRAS} primeiras de cada tipo, depois 1 a cada {@value #INTERVALO} (a pilha custa caro). Sem nome de
 * jogador: so nome da thread, coordenada e quadros.
 */
public final class Amostras {

    /** Tipos de amostra. */
    public enum Tipo { ANINHADO, CRUZADO, PUBLICACAO_POR_CIMA, FORA_DA_PRINCIPAL, PRAZO_VENCIDO }

    /** Quantas amostras ficam por tipo. */
    public static final int POR_TIPO = 16;
    /** As primeiras sempre sao guardadas. */
    public static final int PRIMEIRAS = 16;
    /** Depois das primeiras, 1 a cada este tanto. */
    public static final int INTERVALO = 256;
    /** Quadros por amostra. */
    public static final int QUADROS = 24;

    /** Uma amostra: tipo, coordenada, thread, quadros. */
    public record Amostra(Tipo tipo, int x, int z, String thread, List<StackWalker.StackFrame> quadros) {
    }

    private static final StackWalker ANDADOR = StackWalker.getInstance();

    private final AtomicLongArray vistos = new AtomicLongArray(Tipo.values().length);
    private final List<AtomicReferenceArray<Amostra>> aneis = new ArrayList<>();

    /** Aneis vazios. */
    public Amostras() {
        for (int i = 0; i < Tipo.values().length; i++) {
            aneis.add(new AtomicReferenceArray<>(POR_TIPO));
        }
    }

    /** Conta o evento e, se cair na amostragem, guarda a pilha da thread atual. */
    void registrar(Tipo tipo, int x, int z) {
        long n = vistos.getAndIncrement(tipo.ordinal());
        if (n >= PRIMEIRAS && n % INTERVALO != 0) {
            return;
        }
        List<StackWalker.StackFrame> q = ANDADOR.walk(s -> s.limit(QUADROS).toList());
        aneis.get(tipo.ordinal()).set((int) (n % POR_TIPO), new Amostra(tipo, x, z, Thread.currentThread().getName(), q));
    }

    /** As amostras guardadas do tipo (ordem do anel, sem nulos). */
    public List<Amostra> de(Tipo tipo) {
        AtomicReferenceArray<Amostra> a = aneis.get(tipo.ordinal());
        List<Amostra> r = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            Amostra s = a.get(i);
            if (s != null) {
                r.add(s);
            }
        }
        return r;
    }

    /** Quantos eventos do tipo foram vistos (amostrados ou nao). */
    public long vistos(Tipo tipo) {
        return vistos.get(tipo.ordinal());
    }
}
