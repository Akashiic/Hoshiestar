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

import hoshiestar.regioes.RaiosPorMundo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * As recusas do boot da porta (Degrau C, passo 3; plano, secao 11). Funcao pura: as listas revisadas entram como argumento
 * (producao passa {@link Revisados}, vazias hoje; os testes passam listas com conteudo). Recusar = o modo {@code principal} ou
 * {@code corrigir} nao vale e o mundo fica em {@code contar}, com o motivo no log e em {@code hoshie porta estado}:
 * <ul>
 * <li>modo forte pedido (padrao ou por mundo) sem veredito do passo 1: lista de vereditos vazia, ou alguma injecao exigida sem veredito;</li>
 * <li>jar de terceiros revisado encontrado com SHA-256 diferente dos revisados;</li>
 * <li>{@code regioes.raio_por_mundo} com valor menor que 1 (ou invalido): o raio daquele mundo fica em 3 (vem do leitor, {@link RaiosPorMundo#recusas});</li>
 * <li>nome de mundo que nao existe: so aviso, nunca recusa (so quando o mundo carrega: {@link RaiosPorMundo#naoResolvidos}).</li>
 * </ul>
 */
public final class Recusas {

    private Recusas() {
    }

    /** O resultado: o que recusa os modos fortes, e o que recusa o raio (so avisa, outro efeito). */
    public static final class Resultado {
        /** Motivos que impedem principal/corrigir (vazio = permitido). So preenchido se algum modo forte foi pedido, ou jar diferente. */
        public final List<String> motivosModoForte;
        /** Motivos de recusa do raio por mundo (cada um deixa aquele mundo em 3). */
        public final List<String> motivosRaio;
        /**
         * Motivo pelo qual a porta NAO LIGA (Degrau C, passo 4: o pacote Java 21 esta indisponivel: {@code j21.ligado} desligado,
         * ou a classe 65 ausente ou que nao carrega). null = a porta pode ligar. Diferente de {@link #motivosModoForte}: aquilo
         * deixa o mundo em {@code contar}; isto desliga a porta (comportamento original).
         */
        public final String motivoNaoLiga;

        public Resultado(List<String> motivosModoForte, List<String> motivosRaio) {
            this(motivosModoForte, motivosRaio, null);
        }

        public Resultado(List<String> motivosModoForte, List<String> motivosRaio, String motivoNaoLiga) {
            this.motivosModoForte = Collections.unmodifiableList(motivosModoForte);
            this.motivosRaio = Collections.unmodifiableList(motivosRaio);
            this.motivoNaoLiga = motivoNaoLiga;
        }

        /** Copia deste resultado com o motivo de "a porta nao liga" (null = nenhum). */
        public Resultado comNaoLiga(String motivo) {
            return new Resultado(motivosModoForte, motivosRaio, motivo);
        }

        public boolean modoForteRecusado() {
            return !motivosModoForte.isEmpty();
        }
    }

    /**
     * Avalia. {@code encontrados}: SHA-256 (hex minusculo) do jar de cada terceiro presente (nome do jar sem ".jar", minusculo);
     * so e consultado para os nomes de {@code terceiros}; jar ausente nao recusa.
     */
    public static Resultado avaliar(ParametrosPorta p, Map<String, String> vereditos, List<String> injecoesExigidas,
            Map<String, Set<String>> terceiros, Map<String, String> encontrados) {
        List<String> forte = new ArrayList<String>();
        if (p.ligado && p.pedeModoForte()) {
            if (vereditos == null || vereditos.isEmpty()) {
                forte.add("modo principal/corrigir pedido, mas nao ha veredito do passo 1 para nenhuma injecao (lista de vereditos vazia)");
            } else if (injecoesExigidas != null) {
                for (String i : injecoesExigidas) {
                    if (!vereditos.containsKey(i)) {
                        forte.add("modo principal/corrigir pedido, mas a injecao '" + i + "' nao tem veredito do passo 1");
                    }
                }
            }
        }
        if (p.ligado && terceiros != null) {
            for (Map.Entry<String, Set<String>> t : terceiros.entrySet()) {
                String achado = encontrados == null ? null : encontrados.get(t.getKey());
                if (achado != null && !t.getValue().contains(achado)) {
                    forte.add("jar de terceiros '" + t.getKey() + "' com SHA-256 diferente do revisado (" + achado + "); os mundos ficam em contar");
                }
            }
        }
        return new Resultado(forte, new ArrayList<String>(p.raios.recusas()));
    }

    /**
     * O que vale para o mundo: {"desligado"|"fora"|modo, explicacao}. "fora" = a porta esta ligada mas o mundo nao esta em
     * {@code porta.mundos}. Modo forte recusado vira "contar" com o motivo.
     */
    public static String[] modoEfetivo(ParametrosPorta p, Resultado r, int dim, String nome) {
        if (!p.ligado) {
            return new String[] {"desligado", "porta.ligado: false"};
        }
        if (r.motivoNaoLiga != null) {
            return new String[] {"desligado", "porta recusa ligar: " + r.motivoNaoLiga};
        }
        if (!ParametrosPorta.vale(p.mundos, dim, nome)) {
            return new String[] {"fora", "mundo fora de porta.mundos"};
        }
        String pedido = p.modoPedido(dim, nome);
        if (!ParametrosPorta.CONTAR.equals(pedido) && r.modoForteRecusado()) {
            return new String[] {ParametrosPorta.CONTAR, "pedido " + pedido + " recusado: " + r.motivosModoForte.get(0)};
        }
        return new String[] {pedido, ParametrosPorta.CONTAR.equals(pedido) ? "" : "pedido do config"};
    }
}
