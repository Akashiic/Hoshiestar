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
 * O raio de juncao por mundo ({@code regioes.raio_por_mundo}, Degrau C passo 3; plano, secao 8). Cada item da lista e um mundo
 * (numero da dimensao ou nome, ver {@link ListaPorMundo}) com um valor: um inteiro &gt;= 1 (quantas secoes de 16x16 chunks de
 * distancia, Chebyshev, ainda juntam duas secoes) ou a palavra {@code mundo} (o mundo inteiro e uma regiao so: entra na mesma
 * lista de dimensoes de {@code orcamento.sempre_junto_dimensoes}, ver {@link Regionizador#calcular}; nao ha segunda logica).
 * Valor menor que 1, vazio ou que nao e numero nem {@code mundo}: <b>recusa</b> com motivo ({@link #recusas()}); o raio daquele
 * mundo fica no padrao {@value #PADRAO} (o mesmo de {@link Regionizador#RAIO_JUNCAO}). Mundo por nome que nao existe: so
 * aviso ({@link #naoResolvidos()}). O raio tem teto {@value #MAXIMO} (o custo de uma secao e (2r+1)^2 consultas por recalculo); acima disso: recusa.
 * A ligacao nome-dimensao nunca e desfeita: se o Crucible reaproveitar o numero de uma dimensao descarregada para outro mundo, o raio antigo continua
 * nela (nao verificado se isso acontece); cada {@link Mapa} guarda o raio com que foi feito, entao nao ha mistura dentro de um mapa.
 *
 * <p><b>Threads.</b> A parte lida do yml (os itens) e imutavel. A parte resolvida (que dimensao tem qual raio) so cresce,
 * quando um mundo com nome carrega: {@link #observar} (chamada so de {@link Regionizador#calcular}, na thread do servidor)
 * monta uma tabela nova e a publica por um campo {@code volatile}; a tabela publicada nunca muda. {@link #raioDaDim} e
 * {@link #mundoInteiro} leem so essa tabela, de qualquer thread. Um nome que casa com varias dimensoes vale para todas; item
 * por numero vence item por nome na mesma dimensao.
 */
public final class RaiosPorMundo {

    public static final int PADRAO = Regionizador.RAIO_JUNCAO;
    /** Teto do raio (secoes): o custo de uma secao e (2r+1)^2 consultas na thread do servidor; medido: 16 = 14 ms, 256 = 2,4 s. */
    public static final int MAXIMO = 16;

    /** Um item valido (valor lido). */
    private static final class Item {
        final ListaPorMundo.Entrada e;
        final int raio;
        final boolean inteiro;

        Item(ListaPorMundo.Entrada e, int raio, boolean inteiro) {
            this.e = e;
            this.raio = raio;
            this.inteiro = inteiro;
        }
    }

    /** Tabela publicada: imutavel depois de criada. */
    private static final class Tabela {
        final int[] dims;
        final int[] raios;
        final boolean[] inteiro;
        /** Nomes (minusculos) dos itens por nome que ja casaram com algum mundo. */
        final java.util.Set<String> nomes;

        Tabela(int[] dims, int[] raios, boolean[] inteiro, java.util.Set<String> nomes) {
            this.dims = dims;
            this.raios = raios;
            this.inteiro = inteiro;
            this.nomes = nomes;
        }
    }

    private final List<Item> itens;
    private final List<String> recusas;
    private final List<String> avisos;
    private final boolean temNomes;
    private volatile Tabela tabela;

    private RaiosPorMundo(List<Item> itens, List<String> recusas, List<String> avisos) {
        this.itens = Collections.unmodifiableList(itens);
        this.recusas = Collections.unmodifiableList(recusas);
        this.avisos = Collections.unmodifiableList(avisos);
        boolean nomes = false;
        List<Integer> d = new ArrayList<Integer>();
        List<Item> porNumero = new ArrayList<Item>();
        for (Item i : itens) {
            if (i.e.porNumero) {
                d.add(i.e.dim);
                porNumero.add(i);
            } else {
                nomes = true;
            }
        }
        this.temNomes = nomes;
        int[] dims = new int[d.size()];
        int[] raios = new int[d.size()];
        boolean[] inteiro = new boolean[d.size()];
        for (int k = 0; k < dims.length; k++) {
            dims[k] = d.get(k);
            raios[k] = porNumero.get(k).raio;
            inteiro[k] = porNumero.get(k).inteiro;
        }
        this.tabela = new Tabela(dims, raios, inteiro, Collections.<String>emptySet());
    }

    /** Sem item nenhum: todos os mundos com o padrao. */
    public static RaiosPorMundo semItens() {
        return ler("");
    }

    /** Le o texto de {@code regioes.raio_por_mundo}. Nunca lanca excecao; os problemas ficam em {@link #recusas()} e {@link #avisos()}. */
    public static RaiosPorMundo ler(String texto) {
        ListaPorMundo l = ListaPorMundo.ler("regioes.raio_por_mundo", texto);
        List<Item> itens = new ArrayList<Item>();
        List<String> recusas = new ArrayList<String>();
        for (ListaPorMundo.Entrada e : l.entradas()) {
            String v = e.valor;
            if (v == null || v.isEmpty()) {
                recusas.add("regioes.raio_por_mundo: '" + e.texto + "' sem valor (use '" + e.texto + ":N' com N >= 1, ou '" + e.texto
                        + ":mundo'); o raio desse mundo fica em " + PADRAO);
            } else if (v.toLowerCase(Locale.ROOT).equals("mundo")) {
                itens.add(new Item(e, PADRAO, true));
            } else {
                int n;
                try {
                    n = Integer.parseInt(v);
                } catch (NumberFormatException ex) {
                    recusas.add("regioes.raio_por_mundo: '" + e + "' recusado: valor '" + v + "' nao e numero nem 'mundo'; o raio de '"
                            + e.texto + "' fica em " + PADRAO);
                    continue;
                }
                if (n < 1) {
                    recusas.add("regioes.raio_por_mundo: '" + e + "' recusado: raio menor que 1 (raio 0 quebraria a regra de que a borda"
                            + " de uma regiao nunca encosta em chunk ativo de outra); o raio de '" + e.texto + "' fica em " + PADRAO);
                } else if (n > MAXIMO) {
                    recusas.add("regioes.raio_por_mundo: '" + e + "' recusado: raio maior que " + MAXIMO + " (cada secao custaria (2r+1)^2"
                            + " consultas por recalculo e travaria o tick; para juntar o mundo todo use '" + e.texto + ":mundo'); o raio de '"
                            + e.texto + "' fica em " + PADRAO);
                } else {
                    itens.add(new Item(e, n, false));
                }
            }
        }
        return new RaiosPorMundo(itens, recusas, new ArrayList<String>(l.avisos()));
    }

    /** Os motivos de recusa da leitura (valor &lt; 1, sem valor, nao numerico). Vazio = tudo aceito. */
    public List<String> recusas() {
        return recusas;
    }

    /** Avisos de leitura (item repetido, item sem mundo). */
    public List<String> avisos() {
        return avisos;
    }

    /** Ha algum item aceito (por numero ou por nome)? */
    public boolean vazio() {
        return itens.isEmpty();
    }

    /** Raio de juncao da dimensao (numero): o configurado, ou {@value #PADRAO}. Le so a tabela publicada. */
    public int raioDaDim(int dim) {
        Tabela t = tabela;
        for (int i = 0; i < t.dims.length; i++) {
            if (t.dims[i] == dim) {
                return t.raios[i];
            }
        }
        return PADRAO;
    }

    /** A dimensao foi configurada como "mundo inteiro = uma regiao"? Le so a tabela publicada. */
    public boolean mundoInteiro(int dim) {
        Tabela t = tabela;
        for (int i = 0; i < t.dims.length; i++) {
            if (t.dims[i] == dim) {
                return t.inteiro[i];
            }
        }
        return false;
    }

    /**
     * Liga os itens por nome aos mundos que carregaram (nome do mundo em {@link FotoMundo#nome}). So a thread do servidor (e
     * sincronizada por seguranca). Nome que casa com varias dimensoes vale para todas; dimensao ja configurada por numero
     * nao muda.
     */
    public synchronized void observar(FotoMundo[] mundos) {
        if (!temNomes || mundos == null) {
            return;
        }
        Tabela t = tabela;
        List<Integer> d = new ArrayList<Integer>();
        List<Integer> r = new ArrayList<Integer>();
        List<Boolean> w = new ArrayList<Boolean>();
        boolean mudou = false;
        java.util.Set<String> nomes = new java.util.HashSet<String>(t.nomes);
        for (FotoMundo m : mundos) {
            if (m == null || m.nome == null || m.nome.isEmpty()) {
                continue;
            }
            boolean ja = false;
            for (int i = 0; i < t.dims.length; i++) {
                ja |= t.dims[i] == m.dim;
            }
            for (int i = 0; i < d.size(); i++) {
                ja |= d.get(i) == m.dim;
            }
            String nome = m.nome.toLowerCase(Locale.ROOT);
            for (Item i : itens) {
                if (!i.e.porNumero && i.e.nome.equals(nome)) {
                    // o nome casou com um mundo carregado (mesmo que a dimensao ja tenha raio por numero: sem aviso falso)
                    if (nomes.add(i.e.nome)) {
                        mudou = true;
                    }
                    if (!ja) {
                        mudou = true; // dimensao nova recebe raio por nome (mesmo com o nome ja ligado antes)
                        d.add(m.dim);
                        r.add(i.raio);
                        w.add(i.inteiro);
                    }
                    break;
                }
            }
        }
        if (!mudou) {
            return;
        }
        int n = t.dims.length + d.size();
        int[] dims = java.util.Arrays.copyOf(t.dims, n);
        int[] raios = java.util.Arrays.copyOf(t.raios, n);
        boolean[] inteiro = java.util.Arrays.copyOf(t.inteiro, n);
        for (int k = 0; k < d.size(); k++) {
            dims[t.dims.length + k] = d.get(k);
            raios[t.dims.length + k] = r.get(k);
            inteiro[t.dims.length + k] = w.get(k);
        }
        tabela = new Tabela(dims, raios, inteiro, Collections.unmodifiableSet(nomes));
    }

    /** Itens por nome que ainda nao casaram com nenhum mundo carregado (so aviso: o mundo pode carregar depois). */
    public List<String> naoResolvidos() {
        List<String> r = new ArrayList<String>();
        if (!temNomes) {
            return r;
        }
        for (Item i : itens) {
            if (!i.e.porNumero && !ligado(i)) {
                r.add(i.e.texto);
            }
        }
        return r;
    }

    private boolean ligado(Item i) {
        return tabela.nomes.contains(i.e.nome);
    }

    /** Linhas para o comando: cada item aceito com o estado, as recusas e os nomes sem mundo. */
    public List<String> descrever() {
        List<String> o = new ArrayList<String>();
        for (Item i : itens) {
            String est;
            if (i.e.porNumero) {
                est = "dimensao " + i.e.dim;
            } else {
                est = ligado(i) ? "mundo carregado" : "nome ainda sem mundo carregado (so aviso)";
            }
            o.add("  " + i.e.texto + ": " + (i.inteiro ? "mundo inteiro = uma regiao" : "raio " + i.raio) + " (" + est + ")");
        }
        for (String s : recusas) {
            o.add("  RECUSADO: " + s);
        }
        if (itens.isEmpty() && recusas.isEmpty()) {
            o.add("  (vazio: raio " + PADRAO + " em todos os mundos)");
        }
        return o;
    }
}
