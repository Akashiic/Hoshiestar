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
import java.util.List;
import java.util.Locale;

/**
 * O texto do {@code hoshie porta} (Degrau C). {@code estado} mostra as chaves efetivas por mundo, os motivos de recusa e, com a
 * porta ativa, o modo, o registro e os contadores de cada mundo (passo 5); {@code pilhas [n]} mostra as amostras de pilha
 * guardadas; {@code quem <x> <z>} mostra quem esta pedindo ou carregando o chunk (passo 5); modo = passo 6; injetar = passo 2,
 * so com -Dhoshiestar.porta.teste=true: {@link ComandoInjecao}. Funcao pura sobre os argumentos: nao cita o Minecraft.
 */
public final class ComandoPorta {

    private ComandoPorta() {
    }

    /** O que a porta ativa conta ao comando (a implementacao e {@link GanchosPorta#info()}; null = sem porta). */
    public interface InfoPorta {
        List<String> estado();

        List<String> pilhas(int n);

        List<String> quem(int x, int z);
    }

    public static String ajuda() {
        return "porta [estado|pilhas [n]|quem <x> <z>|modo <m>" + (InjecaoPorta.TESTE ? "|injetar <tipo> ... (teste)" : "") + "] - porta de carga de chunk (Degrau C): estado = chaves efetivas, recusas e contadores por mundo;"
                + " pilhas = amostras de pilha; quem = quem pede ou carrega o chunk (x, z de chunk); modo ainda nao esta implementado (passo 6)" + (InjecaoPorta.TESTE ? "; injetar = ferramentas de teste do passo 2 (sem argumento: a lista)" : "");
    }

    /**
     * Executa. {@code dims} e {@code nomes} descrevem os mundos carregados (mesmo tamanho; {@code nomes} pode ter null).
     * {@code raios}: a tabela de {@code regioes.raio_por_mundo} que o orcamento usa (null = nao informada).
     */
    public static String[] executar(String[] args, int[] dims, String[] nomes, ParametrosPorta p, Recusas.Resultado r,
            RaiosPorMundo raios) {
        return executar(args, dims, nomes, p, r, raios, null);
    }

    /** Como acima, com a porta ativa ({@code info}, pode ser null: sem fachada). */
    public static String[] executar(String[] args, int[] dims, String[] nomes, ParametrosPorta p, Recusas.Resultado r,
            RaiosPorMundo raios, InfoPorta info) {
        List<String> o = new ArrayList<String>();
        try {
            String sub = args.length == 0 ? "estado" : args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("estado")) {
                estado(o, dims, nomes, p, r, raios);
                if (info != null) {
                    o.addAll(info.estado());
                }
            } else if (sub.equals("pilhas")) {
                int n = 3;
                if (args.length > 1) {
                    n = Math.max(1, Math.min(50, Integer.parseInt(args[1].trim())));
                }
                o.add("porta pilhas (ate " + n + " por tipo e mundo):");
                o.addAll(info == null ? semPorta("pilhas") : info.pilhas(n));
            } else if (sub.equals("quem")) {
                if (args.length < 3) {
                    o.add("uso: hoshie porta quem <x> <z>   (x e z em coordenadas de chunk, nao de bloco)");
                } else {
                    int x = Integer.parseInt(args[1].trim());
                    int z = Integer.parseInt(args[2].trim());
                    o.add("porta quem (" + x + ", " + z + "):");
                    o.addAll(info == null ? semPorta("quem") : info.quem(x, z));
                }
            } else if (sub.equals("modo")) {
                o.add("porta modo: ainda nao implementado (passo 6; o modo do hoshiestar.yml vale ate o proximo boot)");
            } else if (sub.equals("injetar")) {
                for (String s : ComandoInjecao.executar(java.util.Arrays.copyOfRange(args, 1, args.length))) {
                    o.add(s);
                }
            } else {
                o.add("uso: hoshie " + ajuda());
            }
        } catch (NumberFormatException e) {
            o.add("numero invalido: " + e.getMessage() + " (uso: hoshie " + ajuda() + ")");
        } catch (RuntimeException e) {
            o.add("erro no comando: " + e);
        }
        return o.toArray(new String[0]);
    }

    private static List<String> semPorta(String sub) {
        List<String> o = new ArrayList<String>();
        o.add("  sem porta ativa neste servidor (porta.ligado: false, ou a porta nao liga: veja 'hoshie porta estado'); nada a mostrar");
        return o;
    }

    private static void estado(List<String> o, int[] dims, String[] nomes, ParametrosPorta p, Recusas.Resultado r, RaiosPorMundo raios) {
        if (p == null || r == null) {
            o.add("porta: chaves ainda nao lidas (o registro do boot nao rodou)");
            return;
        }
        o.add("porta: " + Porta.linhaDeEstado());
        for (String s : InjecaoPorta.linhasDeEstado()) {
            o.add(s); // so com -Dhoshiestar.porta.teste=true (passo 2)
        }
        o.add("porta.ligado: " + p.ligado + (p.ligado ? "" : " (nenhum gancho roda; ligue e reinicie)") + "; leitura.ligado: " + p.leituraLigada
                + "; gravacao.ligado: " + p.gravacaoLigada);
        o.add("porta.modo: " + p.modo + "; mundos: " + (p.mundos.vazia() ? "(todos)" : p.mundos.entradas().toString())
                + "; modo_por_mundo: " + (p.modoPorMundo.vazia() ? "(nenhum)" : p.modoPorMundo.entradas().toString()));
        o.add("porta: aviso_espera_ms " + p.avisoEsperaMs + ", prazo_ms " + p.prazoMs + ", recuo_s " + p.recuoS + ", trava_nao_entrega "
                + p.travaNaoEntrega + ", aninhado_geracao " + p.aninhadoGeracao + ", aninhado_etapa2 " + p.aninhadoEtapa2);
        o.add("leitura: ao_falhar " + p.leituraAoFalhar + "; mundos: " + (p.leituraMundos.vazia() ? "(todos)" : p.leituraMundos.entradas().toString())
                + "; gravacao: max_falhou " + p.maxFalhou + ", prazo_final_s " + p.prazoFinalS + ", mundos: "
                + (p.gravacaoMundos.vazia() ? "(todos)" : p.gravacaoMundos.entradas().toString()));
        if (dims == null || dims.length == 0) {
            o.add("mundos carregados: nenhum informado");
        }
        for (int i = 0; dims != null && i < dims.length; i++) {
            String nome = nomes == null ? null : nomes[i];
            String[] m = Recusas.modoEfetivo(p, r, dims[i], nome);
            String raio = raios == null ? "?" : raios.mundoInteiro(dims[i]) ? "mundo inteiro" : String.valueOf(raios.raioDaDim(dims[i]));
            o.add("  mundo " + dims[i] + (nome == null ? "" : " (" + nome + ")") + ": porta " + m[0] + (m[1].isEmpty() ? "" : " [" + m[1] + "]")
                    + "; leitura " + (p.leituraLigada && ParametrosPorta.vale(p.leituraMundos, dims[i], nome) ? "ligada" : "desligada")
                    + "; gravacao " + (p.gravacaoLigada && ParametrosPorta.vale(p.gravacaoMundos, dims[i], nome) ? "ligada" : "desligada")
                    + "; raio de juncao " + raio);
        }
        o.add("j21.ligado: " + p.j21Ligado + " (pacote Java 21, bytecode 65)");
        o.add("recusas do boot: " + (r.motivosModoForte.isEmpty() && r.motivosRaio.isEmpty() && r.motivoNaoLiga == null ? "nenhuma" : ""));
        if (r.motivoNaoLiga != null) {
            o.add("  porta recusa ligar (Java 21): " + r.motivoNaoLiga);
        }
        for (String s : r.motivosModoForte) {
            o.add("  " + s);
        }
        for (String s : r.motivosRaio) {
            o.add("  " + s);
        }
        if (raios != null) {
            o.add("regioes.raio_por_mundo:");
            o.addAll(raios.descrever());
        }
        List<String> sem = new ArrayList<String>();
        sem.addAll(p.mundos.semMundo(dims == null ? new int[0] : dims, nomes));
        sem.addAll(p.modoPorMundo.semMundo(dims == null ? new int[0] : dims, nomes));
        if (!sem.isEmpty()) {
            o.add("aviso: sem mundo carregado com este nome ou numero (porta.mundos / modo_por_mundo): " + sem + " (so aviso)");
        }
        for (String s : p.avisos) {
            o.add("aviso de leitura do yml: " + s);
        }
    }
}
