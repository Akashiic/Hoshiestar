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
package hoshiestar.ponte21;

/**
 * O que a porta (pacote 65) pede ao jogo: sem tipos do Minecraft, so JDK. A implementacao real (bytecode 52, cita o
 * Minecraft e passa pelo reobf como o resto do servidor) e {@code hoshiestar.porta.JogoPortaMc}; os testes entregam um
 * falso. Estilo de {@code hoshiestar.orcamento.Jogo}. {@code mundo} e o objeto que o gancho passou a
 * {@link PortaPonte#novoMundo}.
 */
public interface JogoPorta {

    /** A thread do tick ({@code MinecraftServer.primaryThread}), ou null se o servidor ainda nao a criou. */
    Thread threadPrincipal();

    /** O numero da dimensao do mundo ({@code world.provider.dimensionId}). */
    int dimensao(Object mundo);

    /** O nome do mundo ({@code world.getWorldInfo().getWorldName()}), ou null. */
    String nomeDoMundo(Object mundo);

    /** O objeto cujo monitor e o do gerenciador de plugins do Bukkit (excecao (b)), ou null. */
    Object gerenciadorDePlugins();

    /** Passa de novo pela guarda do Degrau B (volta da thread de fora, §3.3). Pode bloquear (portao do B). */
    void guardaB(Object mundo);

    /** Carrega (x, z) na thread atual (a principal), pelo caminho normal, e devolve o chunk. */
    Object carregarNaPrincipal(Object mundo, int x, int z);

    /** Linha de aviso do Hoshiestar (pode ter varias linhas de pilha). {@code erro} pode ser null. */
    void aviso(String texto, Throwable erro);
}
