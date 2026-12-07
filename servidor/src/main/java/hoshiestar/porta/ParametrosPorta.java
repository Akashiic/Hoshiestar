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

import hoshiestar.config.HoshiestarConfig;
import hoshiestar.regioes.ListaPorMundo;
import hoshiestar.regioes.RaiosPorMundo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * As chaves {@code porta.*}, {@code leitura.*}, {@code gravacao.*} e {@code regioes.raio_por_mundo} do hoshiestar.yml, ja
 * lidas e conferidas (Degrau C, passo 3; plano, secao 11). Imutavel. Valor invalido: aquela chave usa o padrao e entra em
 * {@link #avisos}. As faixas dos numeros sao so de sanidade (o plano deixa os valores finais para o passo 6; nao verificado).
 * So JDK, config e {@code hoshiestar.regioes}: nada do Minecraft.
 */
public final class ParametrosPorta {

    public static final String CONTAR = "contar", PRINCIPAL = "principal", CORRIGIR = "corrigir";

    public final boolean ligado;
    public final String modo;
    public final ListaPorMundo mundos;
    public final ListaPorMundo modoPorMundo;
    public final int avisoEsperaMs;
    public final int prazoMs;
    public final int recuoS;
    public final boolean travaNaoEntrega;
    public final String aninhadoGeracao;
    public final String aninhadoEtapa2;
    public final boolean leituraLigada;
    public final ListaPorMundo leituraMundos;
    public final String leituraAoFalhar;
    public final boolean gravacaoLigada;
    /** {@code j21.ligado}: interruptor do pacote Java 21 (a porta so liga se ele estiver ligado e a classe 65 carregar). */
    public final boolean j21Ligado;
    public final ListaPorMundo gravacaoMundos;
    public final int maxFalhou;
    public final int prazoFinalS;
    public final RaiosPorMundo raios;
    /** Valores invalidos e itens de lista mal escritos (o que ficou no padrao, e por que). */
    public final List<String> avisos;

    private ParametrosPorta(List<String> av, HoshiestarConfig c) {
        ligado = c.porta_ligado;
        modo = um(av, "porta.modo", c.porta_modo, CONTAR, CONTAR, PRINCIPAL, CORRIGIR);
        mundos = ListaPorMundo.ler("porta.mundos", c.porta_mundos);
        modoPorMundo = ListaPorMundo.ler("porta.modo_por_mundo", c.porta_modoPorMundo);
        for (ListaPorMundo.Entrada e : modoPorMundo.entradas()) {
            if (!ehModo(e.valor)) {
                av.add("porta.modo_por_mundo: '" + e + "' com modo invalido (use contar, principal ou corrigir); esse mundo usa o modo padrao (" + modo + ")");
            }
        }
        avisoEsperaMs = faixa(av, "porta.aviso_espera_ms", c.porta_avisoEsperaMs, 1, 3600000, 1000);
        prazoMs = faixa(av, "porta.prazo_ms", c.porta_prazoMs, 1, 3600000, 5000);
        recuoS = faixa(av, "porta.recuo_s", c.porta_recuoS, 0, 86400, 60);
        travaNaoEntrega = c.porta_travaNaoEntrega;
        aninhadoGeracao = um(av, "porta.aninhado_geracao", c.porta_aninhadoGeracao, "erro", "erro", "contar");
        aninhadoEtapa2 = um(av, "porta.aninhado_etapa2", c.porta_aninhadoEtapa2, "devolver", "devolver", "erro");
        leituraLigada = c.leitura_ligado;
        leituraMundos = ListaPorMundo.ler("leitura.mundos", c.leitura_mundos);
        leituraAoFalhar = um(av, "leitura.ao_falhar", c.leitura_aoFalhar, "quarentena", "quarentena", "parar", "original");
        gravacaoLigada = c.gravacao_ligado;
        j21Ligado = c.j21_ligado;
        gravacaoMundos = ListaPorMundo.ler("gravacao.mundos", c.gravacao_mundos);
        maxFalhou = faixa(av, "gravacao.max_falhou", c.gravacao_maxFalhou, 1, 10000000, 4096);
        prazoFinalS = faixa(av, "gravacao.prazo_final_s", c.gravacao_prazoFinalS, 1, 3600, 30);
        raios = RaiosPorMundo.ler(c.regioes_raioPorMundo);
        av.addAll(mundos.avisos());
        av.addAll(modoPorMundo.avisos());
        av.addAll(leituraMundos.avisos());
        av.addAll(gravacaoMundos.avisos());
        av.addAll(raios.avisos());
        avisos = Collections.unmodifiableList(av);
    }

    public static ParametrosPorta ler(HoshiestarConfig cfg) {
        return new ParametrosPorta(new ArrayList<String>(), cfg);
    }

    public static boolean ehModo(String s) {
        return CONTAR.equals(s) || PRINCIPAL.equals(s) || CORRIGIR.equals(s);
    }

    /** O modo pedido para o mundo (nome pode ser null): o da lista por mundo, se valido, ou o padrao. */
    public String modoPedido(int dim, String nome) {
        ListaPorMundo.Entrada e = modoPorMundo.achar(dim, nome);
        return e != null && ehModo(e.valor) ? e.valor : modo;
    }

    /** Algum modo pedido (padrao ou por mundo) e {@code principal} ou {@code corrigir}? */
    public boolean pedeModoForte() {
        if (!CONTAR.equals(modo)) {
            return true;
        }
        for (ListaPorMundo.Entrada e : modoPorMundo.entradas()) {
            if (ehModo(e.valor) && !CONTAR.equals(e.valor)) {
                return true;
            }
        }
        return false;
    }

    /** O recurso vale para o mundo? Lista vazia = todos. */
    public static boolean vale(ListaPorMundo mundos, int dim, String nome) {
        return mundos.vazia() || mundos.achar(dim, nome) != null;
    }


    private static String um(List<String> av, String chave, String v, String padrao, String... aceitos) {
        String n = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
        for (String a : aceitos) {
            if (a.equals(n)) {
                return a;
            }
        }
        av.add(chave + " = '" + v + "' invalido (use " + java.util.Arrays.toString(aceitos) + "); usando " + padrao);
        return padrao;
    }

    private static int faixa(List<String> av, String chave, int v, int min, int max, int padrao) {
        if (v >= min && v <= max) {
            return v;
        }
        av.add(chave + " = " + v + " fora da faixa " + min + " a " + max + "; usando " + padrao);
        return padrao;
    }
}
