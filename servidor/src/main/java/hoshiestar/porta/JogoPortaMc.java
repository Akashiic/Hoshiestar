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

import hoshiestar.api.Log;
import hoshiestar.ponte21.JogoPorta;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/**
 * O jogo real para a porta (Degrau C, passo 5), no estilo de {@code orcamento/Jogo}: a unica classe da porta que cita o
 * Minecraft (bytecode 52, reofuscada como o resto do servidor). Criada por nome e reflexao por {@link GanchosPorta}, na primeira
 * vez que um gancho precisa dela; o pacote 65 so ve a interface {@link JogoPorta}, sem tipo do Minecraft (por isso nenhum
 * adaptador 65 passa pelo SpecialSource). Registra um ouvinte de {@code WorldEvent.Unload} para tirar o mundo da porta.
 */
public final class JogoPortaMc implements JogoPorta {

    private volatile boolean avisouGuarda;

    public JogoPortaMc() {
        MinecraftForge.EVENT_BUS.register(new Ouvinte());
    }

    @Override
    public Thread threadPrincipal() {
        MinecraftServer s = MinecraftServer.getServer();
        return s == null ? null : s.primaryThread;
    }

    @Override
    public Object gerenciadorDePlugins() {
        return org.bukkit.Bukkit.getServer() == null ? null : org.bukkit.Bukkit.getPluginManager();
    }

    @Override
    public void guardaB(Object mundo) {
        // A volta pela guarda do Degrau B (GanchosAdiados.naoDescarregar) e a forma exata dela sao do passo 6, com o
        // revisor-concorrencia (docs/13 §3.3). Neste passo so existe o modo contar, que nunca devolve uma volta: esta
        // chamada nao deveria acontecer; se acontecer, a thread segue como hoje (carrega sozinha) e o log avisa uma vez.
        if (!avisouGuarda) {
            avisouGuarda = true;
            Log.aviso("porta: a volta pela guarda do B foi pedida, mas a ligacao dela e do passo 6; a thread segue como hoje");
        }
    }

    @Override
    public Object carregarNaPrincipal(Object mundo, int x, int z) {
        // Dreno no tick e do passo 6 (o modo contar nao entrega nada ao dreno). Pelo caminho normal, como o plano manda.
        return ((WorldServer) mundo).theChunkProviderServer.loadChunk(x, z);
    }

    @Override
    public int dimensao(Object mundo) {
        return ((World) mundo).provider.dimensionId;
    }

    @Override
    public String nomeDoMundo(Object mundo) {
        World w = (World) mundo;
        return w.getWorldInfo() == null ? null : w.getWorldInfo().getWorldName();
    }

    @Override
    public void aviso(String texto, Throwable erro) {
        if (erro == null) {
            Log.aviso(texto);
        } else {
            Log.erro(texto, erro);
        }
    }

    /** Descarga de dimensao ({@code CraftServer.unloadWorld} e o caminho do Forge postam {@code WorldEvent.Unload}). */
    public static final class Ouvinte {
        @SubscribeEvent
        public void aoDescarregarMundo(WorldEvent.Unload e) {
            GanchosPorta.mundoDescarregado(e.world);
        }
    }
}
