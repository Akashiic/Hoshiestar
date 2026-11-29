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

/**
 * O que a fase paralela pede ao jogo (plano do Degrau B, passo 6), no estilo de {@code hoshiestar/orcamento/Jogo.java}:
 * a {@link FaseParalela} nao cita o Minecraft, o Bukkit nem o Forge; no servidor quem implementa e
 * {@code ParaleloJogo}, e nos testes um jogo falso. Assim os casos do nucleo (passo 5) rodam de novo com as classes que
 * o servidor usa de verdade ({@link Lote}, {@link Juncao}, {@link Guardas}, {@link FaseParalela}).
 *
 * <p><b>Quem chama o que:</b> {@link #log}, {@link #erro} e {@link #ehThreadPrimaria}: qualquer thread. O resto: so a
 * thread do servidor.
 */
public interface Jogo {

    /** Linha de log do Hoshiestar. */
    void log(String linha);

    /** Erro com a causa. */
    void erro(String linha, Throwable causa);

    /**
     * O objeto em que o {@code callEvent} do Bukkit faz {@code synchronized} (o {@code SimplePluginManager}), ou null se
     * nao der para saber. Sem ele a fase nao abre: todo pedido delegado e todo portao declaram este monitor (decisao
     * 39f; secao 6.4 do doc).
     */
    Object monitorDePlugins();

    /** Fecha a vez do orcamento antes da barreira (secao 7 do plano): a espera nao cai na conta da ultima regiao em serie. */
    void fecharVezDoOrcamento();

    /**
     * O tempo de um lote, medido na thread de regiao, entregue depois da barreira (secao 7): soma na conta da regiao no
     * orcamento. So a thread do servidor chama, uma vez por lote que rodou algum item.
     */
    void tempoDoLote(int regiao, long ns);

    /** A foto dos invariantes da fase (secao 3 do plano): antes de publicar os lotes e depois da barreira. */
    void fotografar(Invariantes.Foto foto);

    /** A marca do vigia: "fase paralela, N lotes" antes da barreira, null depois (secao 7). */
    void marcarVigia(Object marca);

    /** A thread atual e a thread principal do servidor para o Bukkit ({@code isPrimaryThread()})? So para o registro. */
    boolean ehThreadPrimaria();
}
