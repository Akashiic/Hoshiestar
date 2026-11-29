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
package hoshiestar.paralelo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Diagnostico de teste (so com {@code -Dhoshiestar.paralelo.teste=true}; decisao 41d, "pronto quando" do passo 6): quais
 * threads que NAO sao a do servidor nem de regiao chegam a cada guarda, a qualquer momento (com a fase aberta ou nao). E a
 * resposta medida para "a thread de E/S de chunks alcanca alguma guarda ou o portao?". So conta: nome da thread (com os
 * numeros trocados por '#') e operacao. Sem Minecraft.
 */
public final class Diagnostico {

    private Diagnostico() {
    }

    private static final int MAXIMO = 300;
    private static final ConcurrentHashMap<String, AtomicLong> VISTAS = new ConcurrentHashMap<String, AtomicLong>();

    /** Uma guarda foi alcancada pela thread atual. Thread do servidor e threads de regiao nao entram. */
    static void visto(Guardas.Op op) {
        Thread t = Thread.currentThread();
        Thread s = Guardas.servidor;
        if (s == null || t == s || t instanceof ThreadRegiao) {
            return;
        }
        String chave = normalizar(t.getName()) + " -> " + op.name().toLowerCase(java.util.Locale.ROOT)
                + (Guardas.fase == Guardas.RODANDO ? " (fase rodando)" : "");
        AtomicLong c = VISTAS.get(chave);
        if (c == null) {
            if (VISTAS.size() >= MAXIMO) {
                return;
            }
            AtomicLong novo = new AtomicLong();
            c = VISTAS.putIfAbsent(chave, novo);
            if (c == null) {
                c = novo;
            }
        }
        c.incrementAndGet();
    }

    static String normalizar(String nome) {
        if (nome == null) {
            return "(sem nome)";
        }
        StringBuilder b = new StringBuilder(nome.length());
        boolean numero = false;
        for (int i = 0; i < nome.length(); i++) {
            char ch = nome.charAt(i);
            if (ch >= '0' && ch <= '9') {
                if (!numero) {
                    b.append('#');
                }
                numero = true;
            } else {
                b.append(ch);
                numero = false;
            }
        }
        return b.toString();
    }

    /** As linhas "thread -> operacao: vezes", em ordem alfabetica. */
    public static List<String> linhas() {
        List<String> l = new ArrayList<String>();
        for (java.util.Map.Entry<String, AtomicLong> e : VISTAS.entrySet()) {
            l.add(e.getKey() + ": " + e.getValue().get());
        }
        Collections.sort(l);
        return l;
    }

    public static String texto() {
        List<String> l = linhas();
        return l.isEmpty() ? "nenhuma" : l.toString();
    }

    /** So para teste. */
    static void zerar() {
        VISTAS.clear();
    }
}
