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

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.network.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.IProgressUpdate;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;

import java.util.Collection;

/**
 * Os pedidos delegados do jogo (plano do Degrau B, secao 3; passo 6). Cada metodo daqui e a SEGUNDA chamada de um patch
 * "// Hoshiestar - paralelo": a guarda ({@code GanchosParalelo}, {@code GanchosEventos}) disse "delegue" (so diz isso para
 * uma thread de regiao com lote aberto, numa operacao proibida ou fora do dono) e o patch volta com o que este metodo
 * devolver, sem rodar o corpo do metodo original na thread de regiao:
 *
 * <pre>if (Paralelo.LIGADO &amp;&amp; GanchosParalelo.escreverBloco(this, x, z)) return Delegados.setBlock(this, x, y, z, b, meta, flags);</pre>
 *
 * A operacao e sempre o PROPRIO metodo original, chamado de novo na thread do servidor ({@code isPrimaryThread()}
 * verdadeiro), com todos os outros trabalhadores parados; la a guarda passa direto (a thread do servidor esta atendendo um
 * pedido). O que o metodo devolver ou lancar volta para a thread de regiao.
 *
 * <p>As operacoes sao classes com nome (nao lambda nem classe anonima): {@code ParaleloJogo.precarregar} as carrega na
 * thread do servidor, antes da primeira fase, para nenhuma thread de regiao carregar classe nossa no meio de um tile.
 * Nenhum metodo daqui escreve em campo do jogo: so chama o metodo original.
 */
public final class Delegados {

    private Delegados() {
    }

    private static <T> T pedir(Guardas.Op op, Object mundo, boolean comPosicao, int x, int z, Operacao<T> oper) {
        FaseParalela f = FaseParalela.atual;
        if (f == null) {
            try {
                return oper.rodar(); // nunca deveria: a guarda so manda delegar com a fase instalada
            } catch (Throwable t) {
                throw Delegados.<RuntimeException>relancar(t);
            }
        }
        return f.delegar(op, mundo, comPosicao, x, z, oper);
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> RuntimeException relancar(Throwable t) throws E {
        throw (E) t;
    }

    // ---- World

    static final class OpGetBlock implements Operacao<Block> {
        final World w;
        final int x, y, z;

        OpGetBlock(World w, int x, int y, int z) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public Block rodar() {
            return w.getBlock(x, y, z);
        }
    }

    public static Block getBlock(World w, int x, int y, int z) {
        return pedir(Guardas.Op.LER_BLOCO, w, true, x, z, new OpGetBlock(w, x, y, z));
    }

    static final class OpGetTileEntity implements Operacao<TileEntity> {
        final World w;
        final int x, y, z;

        OpGetTileEntity(World w, int x, int y, int z) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public TileEntity rodar() {
            return w.getTileEntity(x, y, z);
        }
    }

    public static TileEntity getTileEntity(World w, int x, int y, int z) {
        return pedir(Guardas.Op.LER_TILE, w, true, x, z, new OpGetTileEntity(w, x, y, z));
    }

    static final class OpSetBlock implements Operacao<Boolean> {
        final World w;
        final int x, y, z, meta, flags;
        final Block b;

        OpSetBlock(World w, int x, int y, int z, Block b, int meta, int flags) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
            this.b = b;
            this.meta = meta;
            this.flags = flags;
        }

        @Override
        public Boolean rodar() {
            return w.setBlock(x, y, z, b, meta, flags) ? Boolean.TRUE : Boolean.FALSE;
        }
    }

    public static boolean setBlock(World w, int x, int y, int z, Block b, int meta, int flags) {
        return pedir(Guardas.Op.ESCREVER_BLOCO, w, true, x, z, new OpSetBlock(w, x, y, z, b, meta, flags)).booleanValue();
    }

    static final class OpSetMeta implements Operacao<Boolean> {
        final World w;
        final int x, y, z, meta, flags;

        OpSetMeta(World w, int x, int y, int z, int meta, int flags) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
            this.meta = meta;
            this.flags = flags;
        }

        @Override
        public Boolean rodar() {
            return w.setBlockMetadataWithNotify(x, y, z, meta, flags) ? Boolean.TRUE : Boolean.FALSE;
        }
    }

    public static boolean setBlockMetadataWithNotify(World w, int x, int y, int z, int meta, int flags) {
        return pedir(Guardas.Op.ESCREVER_META, w, true, x, z, new OpSetMeta(w, x, y, z, meta, flags)).booleanValue();
    }

    static final class OpAvisarVizinho implements Operacao<Void> {
        final World w;
        final int x, y, z;
        final Block b;

        OpAvisarVizinho(World w, int x, int y, int z, Block b) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
            this.b = b;
        }

        @Override
        public Void rodar() {
            w.notifyBlockOfNeighborChange(x, y, z, b);
            return null;
        }
    }

    public static void notifyBlockOfNeighborChange(World w, int x, int y, int z, Block b) {
        pedir(Guardas.Op.AVISAR_VIZINHO, w, true, x, z, new OpAvisarVizinho(w, x, y, z, b));
    }

    static final class OpAddEntity implements Operacao<Boolean> {
        final World w;
        final Entity e;
        final SpawnReason motivo;

        OpAddEntity(World w, Entity e, SpawnReason motivo) {
            this.w = w;
            this.e = e;
            this.motivo = motivo;
        }

        @Override
        public Boolean rodar() {
            return w.addEntity(e, motivo) ? Boolean.TRUE : Boolean.FALSE;
        }
    }

    public static boolean addEntity(World w, Entity e, SpawnReason motivo) {
        return pedir(Guardas.Op.ADD_ENTIDADE, w, e != null, e == null ? 0 : GanchosParalelo.floor(e.posX), e == null ? 0 : GanchosParalelo.floor(e.posZ),
                new OpAddEntity(w, e, motivo)).booleanValue();
    }

    static final class OpRemoveEntity implements Operacao<Void> {
        final World w;
        final Entity e;

        OpRemoveEntity(World w, Entity e) {
            this.w = w;
            this.e = e;
        }

        @Override
        public Void rodar() {
            w.removeEntity(e);
            return null;
        }
    }

    public static void removeEntity(World w, Entity e) {
        pedir(Guardas.Op.TIRAR_ENTIDADE, w, e != null, e == null ? 0 : GanchosParalelo.floor(e.posX), e == null ? 0 : GanchosParalelo.floor(e.posZ),
                new OpRemoveEntity(w, e));
    }

    static final class OpAddTiles implements Operacao<Void> {
        final World w;
        final Collection c;

        OpAddTiles(World w, Collection c) {
            this.w = w;
            this.c = c;
        }

        @Override
        public Void rodar() {
            w.func_147448_a(c);
            return null;
        }
    }

    public static void func_147448_a(World w, Collection c) {
        pedir(Guardas.Op.ADD_TILES, w, false, 0, 0, new OpAddTiles(w, c));
    }

    static final class OpSetTile implements Operacao<Void> {
        final World w;
        final int x, y, z;
        final TileEntity te;

        OpSetTile(World w, int x, int y, int z, TileEntity te) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
            this.te = te;
        }

        @Override
        public Void rodar() {
            w.setTileEntity(x, y, z, te);
            return null;
        }
    }

    public static void setTileEntity(World w, int x, int y, int z, TileEntity te) {
        pedir(Guardas.Op.POR_TILE, w, true, x, z, new OpSetTile(w, x, y, z, te));
    }

    static final class OpRemoveTile implements Operacao<Void> {
        final World w;
        final int x, y, z;

        OpRemoveTile(World w, int x, int y, int z) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        @Override
        public Void rodar() {
            w.removeTileEntity(x, y, z);
            return null;
        }
    }

    public static void removeTileEntity(World w, int x, int y, int z) {
        pedir(Guardas.Op.TIRAR_TILE, w, true, x, z, new OpRemoveTile(w, x, y, z));
    }

    static final class OpChunkModificado implements Operacao<Void> {
        final World w;
        final int x, y, z;
        final TileEntity te;

        OpChunkModificado(World w, int x, int y, int z, TileEntity te) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
            this.te = te;
        }

        @Override
        public Void rodar() {
            w.markTileEntityChunkModified(x, y, z, te);
            return null;
        }
    }

    public static void markTileEntityChunkModified(World w, int x, int y, int z, TileEntity te) {
        pedir(Guardas.Op.CHUNK_MODIFICADO, w, true, x, z, new OpChunkModificado(w, x, y, z, te));
    }

    static final class OpVizinhosMarkDirty implements Operacao<Void> {
        final World w;
        final int x, y, z;
        final Block b;

        OpVizinhosMarkDirty(World w, int x, int y, int z, Block b) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
            this.b = b;
        }

        @Override
        public Void rodar() {
            w.func_147453_f(x, y, z, b);
            return null;
        }
    }

    public static void func_147453_f(World w, int x, int y, int z, Block b) {
        pedir(Guardas.Op.VIZINHO_MARKDIRTY, w, true, x, z, new OpVizinhosMarkDirty(w, x, y, z, b));
    }

    static final class OpAddTile implements Operacao<Void> {
        final World w;
        final TileEntity te;

        OpAddTile(World w, TileEntity te) {
            this.w = w;
            this.te = te;
        }

        @Override
        public Void rodar() {
            w.addTileEntity(te);
            return null;
        }
    }

    public static void addTileEntity(World w, TileEntity te) {
        pedir(Guardas.Op.ADD_TILE, w, te != null, te == null ? 0 : te.xCoord, te == null ? 0 : te.zCoord, new OpAddTile(w, te));
    }

    // ---- WorldServer, MinecraftServer: salvamento

    static final class OpSalvarMundo implements Operacao<Void> {
        final WorldServer w;
        final boolean tudo;
        final IProgressUpdate progresso;

        OpSalvarMundo(WorldServer w, boolean tudo, IProgressUpdate progresso) {
            this.w = w;
            this.tudo = tudo;
            this.progresso = progresso;
        }

        @Override
        public Void rodar() throws Throwable {
            w.saveAllChunks(tudo, progresso);
            return null;
        }
    }

    public static void saveAllChunks(WorldServer w, boolean tudo, IProgressUpdate progresso) {
        pedir(Guardas.Op.SALVAR, w, false, 0, 0, new OpSalvarMundo(w, tudo, progresso));
    }

    static final class OpSalvarTudo implements Operacao<Void> {
        final MinecraftServer s;
        final boolean quieto;

        OpSalvarTudo(MinecraftServer s, boolean quieto) {
            this.s = s;
            this.quieto = quieto;
        }

        @Override
        public Void rodar() throws Throwable {
            s.hoshieSalvarTudo(quieto);
            return null;
        }
    }

    public static void saveAllWorlds(MinecraftServer s, boolean quieto) {
        pedir(Guardas.Op.SALVAR, null, false, 0, 0, new OpSalvarTudo(s, quieto));
    }

    // ---- ChunkProviderServer: carga e chunk faltando

    static final class OpLoadChunk implements Operacao<Chunk> {
        final ChunkProviderServer cps;
        final int cx, cz;
        final Runnable r;

        OpLoadChunk(ChunkProviderServer cps, int cx, int cz, Runnable r) {
            this.cps = cps;
            this.cx = cx;
            this.cz = cz;
            this.r = r;
        }

        @Override
        public Chunk rodar() {
            return cps.loadChunk(cx, cz, r);
        }
    }

    public static Chunk loadChunk(ChunkProviderServer cps, int cx, int cz, Runnable r) {
        return pedir(Guardas.Op.CARGA_CHUNK, cps.worldObj, true, cx << 4, cz << 4, new OpLoadChunk(cps, cx, cz, r));
    }

    static final class OpProvideChunk implements Operacao<Chunk> {
        final ChunkProviderServer cps;
        final int cx, cz;

        OpProvideChunk(ChunkProviderServer cps, int cx, int cz) {
            this.cps = cps;
            this.cx = cx;
            this.cz = cz;
        }

        @Override
        public Chunk rodar() {
            return cps.provideChunk(cx, cz);
        }
    }

    public static Chunk provideChunk(ChunkProviderServer cps, int cx, int cz) {
        return pedir(Guardas.Op.FALTA_CHUNK, cps.worldObj, true, cx << 4, cz << 4, new OpProvideChunk(cps, cx, cz));
    }

    // ---- NetHandlerPlayServer: pacote

    static final class OpPacote implements Operacao<Void> {
        final NetHandlerPlayServer n;
        final Packet p;

        OpPacote(NetHandlerPlayServer n, Packet p) {
            this.n = n;
            this.p = p;
        }

        @Override
        public Void rodar() {
            n.sendPacket(p);
            return null;
        }
    }

    public static void sendPacket(NetHandlerPlayServer n, Packet p) {
        pedir(Guardas.Op.PACOTE, null, false, 0, 0, new OpPacote(n, p));
    }

    /** As classes das operacoes, para {@code ParaleloJogo.precarregar}. */
    static Class<?>[] classes() {
        return new Class<?>[] {OpGetBlock.class, OpGetTileEntity.class, OpSetBlock.class, OpSetMeta.class, OpAvisarVizinho.class,
            OpAddEntity.class, OpRemoveEntity.class, OpAddTiles.class, OpSetTile.class, OpRemoveTile.class, OpChunkModificado.class,
            OpVizinhosMarkDirty.class, OpAddTile.class, OpSalvarMundo.class, OpSalvarTudo.class, OpLoadChunk.class, OpProvideChunk.class,
            OpPacote.class};
    }
}
