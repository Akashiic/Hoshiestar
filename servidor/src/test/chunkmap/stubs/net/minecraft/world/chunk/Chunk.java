// Hoshiestar - stub de TESTE (so para o teste isolado do chunkmap; nunca vai para o jar):
// so o que ChunkBlockHashMap e os testes usam: as coordenadas (xPosition/zPosition) e o construtor (x, z).
package net.minecraft.world.chunk;
public class Chunk {
    public final int xPosition;
    public final int zPosition;
    public Chunk(int x, int z) { this.xPosition = x; this.zPosition = z; }
    @Override public String toString() { return "Chunk(" + xPosition + "," + zPosition + ")"; }
}
