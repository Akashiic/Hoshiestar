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
package hoshiestar.regioes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Leitor das listas por mundo do hoshiestar.yml (Degrau C, passo 3; plano, secoes 8 e 11): texto separado por virgula, cada
 * item e um mundo, dado por <b>numero da dimensao</b> ({@code 7}) ou por <b>nome</b> ({@code survival}), com um valor
 * opcional depois do ultimo {@code :} ({@code survival:3}, {@code skyblock:mundo}). Exemplos: {@code "survival:3,smp:2,skyblock:mundo"},
 * {@code "survival,smp,7"}. Um item que e numero inteiro (com sinal) e dimensao; qualquer outro e nome. Nome sem diferenca
 * entre maiusculas e minusculas. O nome so e ligado a uma dimensao quando o mundo carrega ({@link #casa}); nome que nao
 * existe nao e erro aqui (quem usa so avisa). Item repetido (mesmo numero ou mesmo nome): vale o ultimo, com aviso.
 *
 * <p>So texto e numeros: sem Minecraft, sem estado mutavel (imutavel depois de lido; pode ser lido de qualquer thread).
 */
public final class ListaPorMundo {

    /** Um item da lista. */
    public static final class Entrada {
        /** O mundo como o admin escreveu (sem espacos nas pontas). */
        public final String texto;
        /** true = {@link #dim} vale; false = e um nome. */
        public final boolean porNumero;
        public final int dim;
        /** O nome em minusculas (so se {@code !porNumero}). */
        public final String nome;
        /** O que veio depois do ultimo ':' (sem espacos), ou null se nao tinha ':'. Pode ser "". */
        public final String valor;

        Entrada(String texto, boolean porNumero, int dim, String nome, String valor) {
            this.texto = texto;
            this.porNumero = porNumero;
            this.dim = dim;
            this.nome = nome;
            this.valor = valor;
        }

        @Override
        public String toString() {
            return texto + (valor == null ? "" : ":" + valor);
        }
    }

    private final List<Entrada> entradas;
    private final List<String> avisos;

    private ListaPorMundo(List<Entrada> entradas, List<String> avisos) {
        this.entradas = Collections.unmodifiableList(entradas);
        this.avisos = Collections.unmodifiableList(avisos);
    }

    /** Lista vazia. */
    public static ListaPorMundo listaVazia() {
        return new ListaPorMundo(new ArrayList<Entrada>(), new ArrayList<String>());
    }

    /** Le o texto (null ou vazio = lista vazia). Nunca lanca excecao. {@code chave} so entra nos avisos. */
    public static ListaPorMundo ler(String chave, String texto) {
        List<Entrada> r = new ArrayList<Entrada>();
        List<String> av = new ArrayList<String>();
        if (texto != null) {
            for (String item : texto.split(",")) {
                item = item.trim();
                if (item.isEmpty()) {
                    continue;
                }
                String t = item;
                String valor = null;
                int c = item.lastIndexOf(':');
                if (c >= 0) {
                    t = item.substring(0, c).trim();
                    valor = item.substring(c + 1).trim();
                }
                if (t.isEmpty()) {
                    av.add(chave + ": item '" + item + "' sem nome de mundo nem numero de dimensao; ignorado");
                    continue;
                }
                Entrada e;
                try {
                    e = new Entrada(t, true, Integer.parseInt(t), null, valor);
                } catch (NumberFormatException ex) {
                    e = new Entrada(t, false, 0, t.toLowerCase(Locale.ROOT), valor);
                }
                for (int i = 0; i < r.size(); i++) {
                    Entrada o = r.get(i);
                    if (o.porNumero == e.porNumero && (e.porNumero ? o.dim == e.dim : o.nome.equals(e.nome))) {
                        av.add(chave + ": '" + t + "' aparece duas vezes; vale a ultima (" + e + ")");
                        r.remove(i);
                        break;
                    }
                }
                r.add(e);
            }
        }
        return new ListaPorMundo(r, av);
    }

    public List<Entrada> entradas() {
        return entradas;
    }

    public boolean vazia() {
        return entradas.isEmpty();
    }

    /** Avisos da leitura (item sem mundo, item repetido). */
    public List<String> avisos() {
        return avisos;
    }

    /** O item e este mundo? Numero casa com a dimensao; nome casa com o nome do mundo (null = nome ainda desconhecido). */
    public static boolean casa(Entrada e, int dim, String nomeDoMundo) {
        if (e.porNumero) {
            return e.dim == dim;
        }
        return nomeDoMundo != null && e.nome.equals(nomeDoMundo.toLowerCase(Locale.ROOT));
    }

    /**
     * O item que vale para o mundo (dimensao, nome): o por numero primeiro, depois o por nome; null se nenhum. Lista de
     * "mundos" vazia nao passa por aqui (quem usa decide que vazio = todos).
     */
    public Entrada achar(int dim, String nomeDoMundo) {
        Entrada porNome = null;
        for (Entrada e : entradas) {
            if (e.porNumero && e.dim == dim) {
                return e;
            }
            if (!e.porNumero && porNome == null && casa(e, dim, nomeDoMundo)) {
                porNome = e;
            }
        }
        return porNome;
    }

    /** Os itens por nome que nao casam com nenhum dos mundos dados (so avisa: o mundo pode carregar depois). */
    public List<String> semMundo(int[] dims, String[] nomes) {
        List<String> r = new ArrayList<String>();
        for (Entrada e : entradas) {
            boolean achou = false;
            for (int i = 0; i < dims.length && !achou; i++) {
                achou = casa(e, dims[i], nomes == null ? null : nomes[i]);
            }
            if (!achou) {
                r.add(e.texto);
            }
        }
        return r;
    }
}
