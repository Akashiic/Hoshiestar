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

import hoshiestar.comando.ComandoHoshie;
import hoshiestar.orcamento.Orcamento;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import org.bukkit.command.CommandSender;

/** Registra o subcomando {@code hoshie porta} (chamado com o servidor de pe). O texto esta em {@link ComandoPorta}. */
public final class ComandoPortaJogo {

    private ComandoPortaJogo() {
    }

    public static void instalar() {
        ComandoHoshie.registrar(new ComandoHoshie.Subcomando() {
            @Override
            public String nome() {
                return "porta";
            }

            @Override
            public String ajuda() {
                return ComandoPorta.ajuda();
            }

            @Override
            public void executar(CommandSender quem, String[] args) {
                WorldServer[] ws = DimensionManager.getWorlds();
                int n = ws == null ? 0 : ws.length;
                int[] dims = new int[n];
                String[] nomes = new String[n];
                int k = 0;
                for (int i = 0; i < n; i++) {
                    WorldServer w = ws[i];
                    if (w == null || w.provider == null) {
                        continue;
                    }
                    dims[k] = w.provider.dimensionId;
                    nomes[k++] = w.getWorldInfo() != null ? w.getWorldInfo().getWorldName() : null;
                }
                dims = java.util.Arrays.copyOf(dims, k);
                nomes = java.util.Arrays.copyOf(nomes, k);
                final ComandoPorta.InfoPorta base = GanchosPorta.info();
                final WorldServer[] mundos = ws;
                ComandoPorta.InfoPorta info = new ComandoPorta.InfoPorta() {
                    @Override
                    public java.util.List<String> estado() {
                        return base.estado();
                    }

                    @Override
                    public java.util.List<String> pilhas(int n) {
                        return base.pilhas(n);
                    }

                    @Override
                    public java.util.List<String> quem(int x, int z) {
                        // responde em qualquer servidor: alem do registro da porta, diz se o chunk esta no mapa de cada mundo
                        java.util.List<String> o = new java.util.ArrayList<String>(base.quem(x, z));
                        for (int i = 0; mundos != null && i < mundos.length; i++) {
                            WorldServer w = mundos[i];
                            if (w == null || w.provider == null || w.theChunkProviderServer == null) {
                                continue;
                            }
                            boolean carregado = w.theChunkProviderServer.loadedChunkHashMap_KC != null
                                    && w.theChunkProviderServer.loadedChunkHashMap_KC.rawThermos().get(x, z) != null;
                            o.add("  mundo " + w.provider.dimensionId + ": chunk (" + x + ", " + z + ") " + (carregado ? "esta no mapa" : "nao esta no mapa"));
                        }
                        return o;
                    }
                };
                for (String s : ComandoPorta.executar(args, dims, nomes, Porta.parametros(), Porta.recusas(), Orcamento.parametros().raios, info)) {
                    quem.sendMessage(s);
                }
            }
        });
    }
}
