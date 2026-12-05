// Hoshiestar - stub de TESTE (so para o TesteFaseJogo; nunca vai para o jar): firewall falso do
// Akashic-World-Firewall. O OrdenadaJogo acha a classe por com/akashic/worldfirewall/WorldMutationGuard.class e chama
// allowTileEntityTick(TileEntity, World) por reflexao (estatico, devolve boolean).
// Comportamento deduzido do teste: NEGADOS = tiles que o firewall nega; perguntas = quantas vezes foi perguntado;
// ultimoMundo = o mundo da ultima pergunta.
package com.akashic.worldfirewall;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

public final class WorldMutationGuard {
    public static final List<TileEntity> NEGADOS = new ArrayList<TileEntity>();
    public static int perguntas;
    public static World ultimoMundo;

    private WorldMutationGuard() {}

    public static boolean allowTileEntityTick(TileEntity te, World w) {
        perguntas++;
        ultimoMundo = w;
        return !NEGADOS.contains(te);
    }
}
