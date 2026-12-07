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

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import hoshiestar.api.Log;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.terraingen.ChunkProviderEvent;
import net.minecraftforge.event.terraingen.PopulateChunkEvent;
import net.minecraftforge.event.world.ChunkDataEvent;
import net.minecraftforge.event.world.ChunkEvent;
import net.minecraftforge.event.world.WorldEvent;

import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Degrau C, passo 2: a parte das ferramentas de teste que cita o Minecraft (ouvintes do Forge, o comeco de cada tick e
 * as cargas de chunk). So existe com {@code -Dhoshiestar.porta.teste=true}: {@link #instalar()} nao registra nada sem a
 * propriedade. O comando so anota ({@link ComandoInjecao}); aqui a thread certa executa: a principal, no comeco do tick
 * (pedidos), a thread que roda o evento (alvos armados) ou a File IO Thread (gancho de {@code RegionFile.write}, em
 * {@link InjecaoGravacao}). Cada acao e contada e vai para o log com o nome da thread.
 */
public final class InjecaoJogo {

    private static final Set<String> VIGIADOS = ConcurrentHashMap.newKeySet();
    /** Texto de 70000 caracteres: o {@code writeUTF} do NBT lanca com mais de 65535 bytes. */
    private static final String LONGO = longo();
    /** Mundo (dimensao) -> tick limite para o descarregamento pedido acontecer; passado o prazo, a regra de gravacao do mundo inteiro e tirada. */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, Long> DIM_PRAZO = new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    private static final long DIM_PRAZO_TICKS = 200L;
    private static volatile long TICK_TOTAL;

    private InjecaoJogo() {
    }

    private static String longo() {
        char[] c = new char[70000];
        java.util.Arrays.fill(c, 'a');
        return new String(c);
    }

    /** Chamado com o servidor de pe (hoshiestar.Servidor). Sem a propriedade nao faz nada. */
    public static void instalar() {
        if (!InjecaoPorta.TESTE) {
            return;
        }
        MinecraftForge.EVENT_BUS.register(new OuvinteEventos());
        FMLCommonHandler.instance().bus().register(new OuvinteTick());
        Log.aviso("porta: ferramentas de TESTE ligadas (-D" + InjecaoPorta.PROPRIEDADE + "=true): 'hoshie porta injetar'. Nunca use em producao.");
    }

    /** Diz ao gancho de gravacao qual pasta e de qual dimensao (a do AnvilChunkLoader de cada mundo carregado). */
    static void registrarPastas() {
        WorldServer[] ws = DimensionManager.getWorlds();
        for (int i = 0; ws != null && i < ws.length; i++) {
            WorldServer w = ws[i];
            if (w != null && w.theChunkProviderServer != null && w.provider != null && w.theChunkProviderServer.currentChunkLoader instanceof AnvilChunkLoader) {
                InjecaoGravacao.registrarPasta(((AnvilChunkLoader) w.theChunkProviderServer.currentChunkLoader).chunkSaveLocation, w.provider.dimensionId);
            }
        }
    }

    private static String chave(int dim, int cx, int cz) {
        return dim + ":" + cx + ":" + cz;
    }

    private static String id(Object o) {
        return "@" + Integer.toHexString(System.identityHashCode(o));
    }

    /** A carga que a thread de fora pede: a mesma chamada que um plugin faz (CraftWorld.getChunkAt = CPS.loadChunk(x,z)). */
    static final InjecaoThreads.Carga CARGA = new InjecaoThreads.Carga() {
        @Override
        public String carregar(int dim, int cx, int cz) {
            WorldServer w = DimensionManager.getWorld(dim);
            if (w == null) {
                return "mundo " + dim + " nao carregado";
            }
            Chunk c = w.theChunkProviderServer.loadChunk(cx, cz);
            return c == null ? "devolveu null" : "devolveu o chunk " + id(c);
        }
    };

    // ---- ouvintes de eventos (a thread que roda o evento executa)

    public static final class OuvinteEventos {

        /** Erro de NBT na gravacao: poe um texto longo demais no NBT que vai para a fila de gravacao. */
        @SubscribeEvent
        public void aoSalvar(ChunkDataEvent.Save e) {
            Chunk c = e.getChunk();
            if (c == null || c.worldObj == null || e.getData() == null) {
                return;
            }
            int dim = c.worldObj.provider.dimensionId;
            if (!InjecaoPorta.alvoCasa("nbt", dim, c.xPosition, c.zPosition)) {
                return;
            }
            long visto = InjecaoPorta.contar("nbt.saves_vistos"); // salvamentos que o alvo viu, com veneno ou sem
            if (InjecaoPorta.dispara("nbt", dim, c.xPosition, c.zPosition)) {
                e.getData().getCompoundTag("Level").setString("PortaTesteVeneno", LONGO);
                InjecaoPorta.registrar("nbt: o salvamento #" + visto + " de (" + c.xPosition + ", " + c.zPosition + ") no mundo " + dim
                        + " leva um texto de 70000 caracteres; a gravacao vai lancar UTFDataFormatException");
            } else {
                InjecaoPorta.registrar("nbt: o salvamento #" + visto + " de (" + c.xPosition + ", " + c.zPosition + ") no mundo " + dim
                        + " passou SEM veneno (o alvo ja foi consumido); se ele chegar depois de um salvamento envenenado, pode trocar a entrada na fila de gravacao");
            }
        }

        /** Aninhado na etapa 2: o ChunkDataEvent.Load sai dentro de CIP.callStage2, antes de o chunk entrar no mapa. */
        @SubscribeEvent
        public void aoLerDados(ChunkDataEvent.Load e) {
            Chunk c = e.getChunk();
            if (c == null || c.worldObj == null || !InjecaoPorta.armado("aninhado_etapa2")) {
                return;
            }
            int dim = c.worldObj.provider.dimensionId;
            if (InjecaoPorta.dispara("aninhado_etapa2", dim, c.xPosition, c.zPosition)) {
                nested("etapa 2 (ChunkDataEvent.Load)", dim, c.xPosition, c.zPosition);
            }
        }

        /** Terreno: aninhado na geracao e erro no gerador. O chunk ainda nao foi publicado. */
        @SubscribeEvent
        public void aoGerarTerreno(ChunkProviderEvent.ReplaceBiomeBlocks e) {
            if (e.world == null || !(InjecaoPorta.armado("aninhado_geracao") || InjecaoPorta.armado("erro_terreno"))) {
                return;
            }
            int dim = e.world.provider.dimensionId;
            if (InjecaoPorta.dispara("aninhado_geracao", dim, e.chunkX, e.chunkZ)) {
                nested("geracao do terreno (ReplaceBiomeBlocks)", dim, e.chunkX, e.chunkZ);
            }
            if (InjecaoPorta.dispara("erro_terreno", dim, e.chunkX, e.chunkZ)) {
                InjecaoPorta.registrar("erro no terreno: lanco RuntimeException na geracao de (" + e.chunkX + ", " + e.chunkZ + ") no mundo " + dim);
                throw new IllegalStateException("[porta-teste] erro injetado no gerador de terreno de (" + e.chunkX + ", " + e.chunkZ + ") no mundo " + dim);
            }
        }

        /** Populacao: aninhado e erro. O chunk ja esta no mapa. */
        @SubscribeEvent
        public void aoPopular(PopulateChunkEvent.Pre e) {
            if (e.world == null || !(InjecaoPorta.armado("aninhado_populacao") || InjecaoPorta.armado("erro_populacao"))) {
                return;
            }
            int dim = e.world.provider.dimensionId;
            if (InjecaoPorta.dispara("aninhado_populacao", dim, e.chunkX, e.chunkZ)) {
                nested("populacao (PopulateChunkEvent.Pre)", dim, e.chunkX, e.chunkZ);
            }
            if (InjecaoPorta.dispara("erro_populacao", dim, e.chunkX, e.chunkZ)) {
                InjecaoPorta.registrar("erro na populacao: lanco RuntimeException na populacao de (" + e.chunkX + ", " + e.chunkZ + ") no mundo " + dim);
                throw new IllegalStateException("[porta-teste] erro injetado na populacao de (" + e.chunkX + ", " + e.chunkZ + ") no mundo " + dim);
            }
        }

        /** Excecao (c): a thread da parada pede carga. WorldEvent.Save de um mundo com o servidor ja parando. */
        @SubscribeEvent
        public void aoSalvarMundo(WorldEvent.Save e) {
            if (!InjecaoPorta.armado("excecao_parada") || e.world == null) {
                return;
            }
            MinecraftServer s = MinecraftServer.getServer();
            // parando: o laco ja saiu (stop, ou initiateShutdown do gancho da parada) OU esta e a thread do SIGTERM
            // (ServerShutdownThread chama stopServer sem initiateShutdown quando a parada do Hoshiestar esta desligada)
            if (!parando(s)) {
                return;
            }
            int dim = e.world.provider.dimensionId;
            int[] a = InjecaoPorta.coordenadasDe("excecao_parada"); // {mundo, cx, cz}
            if (a != null && a[0] == dim && InjecaoPorta.dispara("excecao_parada", dim, a[1], a[2])) {
                InjecaoPorta.contar("excecao.parada");
                String r;
                try {
                    r = CARGA.carregar(dim, a[1], a[2]);
                } catch (Throwable t) {
                    r = "lancou " + t;
                }
                InjecaoPorta.registrar("excecao (c): a thread da parada (o servidor ja nao roda) pediu a carga de (" + a[1] + ", " + a[2] + ") no mundo " + dim + ": " + r);
            }
        }

        @SubscribeEvent
        public void aoPublicar(ChunkEvent.Load e) {
            Chunk c = e.getChunk();
            if (c == null || c.worldObj == null || VIGIADOS.isEmpty()) {
                return;
            }
            String k = chave(c.worldObj.provider.dimensionId, c.xPosition, c.zPosition);
            if (VIGIADOS.contains(k)) {
                long n = InjecaoPorta.contar("publicacoes." + k);
                InjecaoPorta.registrar("publicacao #" + n + " do chunk (" + c.xPosition + ", " + c.zPosition + ") mundo " + c.worldObj.provider.dimensionId
                        + ": objeto " + id(c) + (n > 1 ? "  <-- PUBLICADO DE NOVO (objeto diferente do anterior se o id mudou)" : ""));
            }
        }

        @SubscribeEvent
        public void aoDescarregar(ChunkEvent.Unload e) {
            Chunk c = e.getChunk();
            if (c == null || c.worldObj == null || VIGIADOS.isEmpty()) {
                return;
            }
            String k = chave(c.worldObj.provider.dimensionId, c.xPosition, c.zPosition);
            if (VIGIADOS.contains(k)) {
                InjecaoPorta.contar("descargas." + k);
                InjecaoPorta.registrar("descarga do chunk (" + c.xPosition + ", " + c.zPosition + ") mundo " + c.worldObj.provider.dimensionId + ": objeto " + id(c));
            }
        }

        @SubscribeEvent
        public void aoCarregarMundo(WorldEvent.Load e) {
            registrarPastas();
        }

        @SubscribeEvent
        public void aoDescarregarMundo(WorldEvent.Unload e) {
            if (e.world == null) {
                return;
            }
            int dim = e.world.provider.dimensionId;
            DIM_PRAZO.remove(Integer.valueOf(dim));
            // o salvamento do descarregamento ja rodou (CraftServer.unloadWorld salva e da flush antes de postar o evento): a regra de
            // gravacao do mundo inteiro cumpriu o papel e sai, senao o mundo, aberto de novo, gravaria com falha. Na parada do servidor
            // (laco ja parou, OU esta e a thread do SIGTERM, ServerShutdownThread, com isServerRunning() ainda verdadeiro) nao mexe:
            // la a regra e quem garante que a gravacao da parada tambem falha.
            MinecraftServer srv = MinecraftServer.getServer();
            int tiradas = dim != 0 && srv != null && !parando(srv) ? InjecaoGravacao.removerMundoInteiro(dim) : 0;
            String tirou = tiradas > 0 ? "; a regra de gravacao do mundo inteiro foi TIRADA (" + tiradas + ")" : "";
            if (InjecaoPorta.contagem("dimensao." + dim + ".pedida") > 0) {
                InjecaoPorta.contar("dimensao." + dim + ".descarregou");
                InjecaoPorta.registrar("o mundo " + dim + " descarregou (WorldEvent.Unload); gravacoes que falharam desde o inicio do teste: " + InjecaoPorta.contagem("gravacao.falha_io")
                        + " IOException, " + InjecaoPorta.contagem("gravacao.falha_runtime") + " RuntimeException; nenhum aviso proprio do servidor sobre dado perdido" + tirou);
            } else if (tiradas > 0) {
                InjecaoPorta.registrar("o mundo " + dim + " descarregou (WorldEvent.Unload, sem pedido de 'dimensao')" + tirou);
            }
        }
    }

    /** Servidor parando: o laco ja saiu, OU esta e a thread do SIGTERM (ServerShutdownThread chama stopServer com isServerRunning() ainda verdadeiro). */
    private static boolean parando(MinecraftServer s) {
        return s != null && (!s.isServerRunning() || Thread.currentThread() instanceof org.bukkit.craftbukkit.v1_7_R4.util.ServerShutdownThread);
    }

    private static void nested(String onde, int dim, int cx, int cz) {
        InjecaoPorta.contar("aninhado.pedido");
        WorldServer w = DimensionManager.getWorld(dim);
        if (w == null) {
            InjecaoPorta.registrar("aninhado: mundo " + dim + " nao carregado");
            return;
        }
        VIGIADOS.add(chave(dim, cx, cz));
        InjecaoPorta.registrar("aninhado: DENTRO da " + onde + " de (" + cx + ", " + cz + ") a thread pede o MESMO chunk de novo");
        String r;
        try {
            Chunk c = w.theChunkProviderServer.loadChunk(cx, cz);
            r = c == null ? "devolveu null" : "devolveu o chunk " + id(c);
        } catch (Throwable t) {
            InjecaoPorta.contar("aninhado.lancou");
            r = "LANCOU " + t;
        }
        InjecaoPorta.registrar("aninhado: a segunda carga de (" + cx + ", " + cz + ") voltou: " + r);
    }

    // ---- o comeco de cada tick (thread principal)

    public static final class OuvinteTick {
        private int ticks;

        @SubscribeEvent
        public void aoTicar(TickEvent.ServerTickEvent e) {
            if (e.phase != TickEvent.Phase.START) {
                return;
            }
            if (ticks++ % 20 == 0 || ComandoInjecao.haPedido()) {
                try {
                    registrarPastas();
                } catch (Throwable t) {
                    InjecaoPorta.contar("pastas.erro");
                }
            }
            TICK_TOTAL++; // so a thread principal escreve
            if (!DIM_PRAZO.isEmpty()) {
                vigiarDimensoes(TICK_TOTAL);
            }
            ComandoInjecao.Pedido p;
            while ((p = ComandoInjecao.tirar()) != null) {
                try {
                    executar(p);
                } catch (Throwable t) {
                    InjecaoPorta.contar("pedido.terminou_com_excecao");
                    InjecaoPorta.registrar("o pedido " + p.tipo + " terminou com excecao: " + t);
                    if (p.tipo.startsWith("carregar_erro_") || t instanceof VirtualMachineError || t instanceof ThreadDeath) {
                        // erro injetado de proposito: sobe como o defeito de hoje (derruba o servidor de teste)
                        if (t instanceof RuntimeException) {
                            throw (RuntimeException) t;
                        }
                        if (t instanceof Error) {
                            throw (Error) t;
                        }
                    }
                }
            }
            InjecaoThreads.passoDaPrincipal();
        }
    }

    /** Pedido de descarregar mundo que o servidor nao cumpriu (evento cancelado por plugin, mundo fora do console...): tira a regra "sempre" do mundo. */
    private static void vigiarDimensoes(long agora) {
        for (java.util.Map.Entry<Integer, Long> en : DIM_PRAZO.entrySet()) {
            int dim = en.getKey();
            if (DimensionManager.getWorld(dim) == null) {
                DIM_PRAZO.remove(en.getKey());
            } else if (agora >= en.getValue()) {
                DIM_PRAZO.remove(en.getKey());
                InjecaoGravacao.removerMundoInteiro(dim);
                InjecaoPorta.contar("dimensao." + dim + ".nao_descarregou");
                InjecaoPorta.registrar("dimensao " + dim + ": o mundo NAO descarregou em " + DIM_PRAZO_TICKS + " ticks (pedido recusado ou cancelado); a regra de gravacao do mundo inteiro foi tirada");
            }
        }
    }

    private static boolean noDisco(WorldServer w, int cx, int cz) {
        Object l = w.theChunkProviderServer.currentChunkLoader;
        return l instanceof AnvilChunkLoader && ((AnvilChunkLoader) l).chunkExists(w, cx, cz);
    }

    private static void recusar(ComandoInjecao.Pedido p, String motivo) {
        if (p.tipo.equals("dimensao")) {
            InjecaoGravacao.removerMundoInteiro(p.dim); // a regra "sempre" do mundo inteiro nao pode ficar ativa sem o descarregamento
            motivo += " (a regra de gravacao do mundo inteiro foi tirada)";
        }
        InjecaoPorta.contar("pedido.nao_aplicavel");
        InjecaoPorta.registrar(p.tipo + ": NAO APLICAVEL em mundo " + p.dim + " chunk (" + p.cx + ", " + p.cz + "): " + motivo);
    }

    /** marcar, ler e descarregar: o marcador de dado novo (bau com papel de nome unico no ponto fixo do chunk). Roda na principal. */
    private static void marcador(ComandoInjecao.Pedido p, WorldServer w, ChunkProviderServer cps) {
        final int x = InjecaoMarca.x(p.cx), y = InjecaoMarca.Y, z = InjecaoMarca.z(p.cz);
        final String onde = "mundo " + p.dim + ", chunk (" + p.cx + ", " + p.cz + ")";
        boolean carregado = cps.chunkExists(p.cx, p.cz);
        boolean disco = noDisco(w, p.cx, p.cz);
        String estado = "estava carregado: " + (carregado ? "sim" : "nao") + "; no disco: " + (disco ? "sim" : "nao");
        if (p.tipo.equals("descarregar")) {
            if (!carregado) {
                recusar(p, "o chunk nao esta carregado (nada a descarregar)");
                return;
            }
            VIGIADOS.add(chave(p.dim, p.cx, p.cz));
            cps.unloadChunksIfNotNearSpawn(p.cx, p.cz);
            boolean naFila = cps.chunksToUnload.contains(p.cx, p.cz);
            InjecaoPorta.contar(naFila ? "descarregar.na_fila" : "descarregar.recusado");
            InjecaoPorta.registrar("descarregar: " + onde + ": " + (naFila ? "pedido; o chunk entrou na fila de descarga; pode nao descer se houver jogador no mundo, evento cancelado ou ticket que o segure; se descer, e no proximo tick do mundo e e salvo ao descer (veja 'descarga do chunk')"
                    : "o chunk NAO entrou na fila (dentro da area do spawn, ou com atualizacao de luz pendente): nada sera descarregado"));
            return;
        }
        if (p.tipo.equals("ler")) {
            if (!carregado && !disco) {
                InjecaoPorta.contar("ler.sem_dado");
                InjecaoPorta.registrar("ler: " + onde + ": " + estado + "; marca = NENHUMA (o chunk nao esta na memoria nem no disco; nao gero terreno para ler)");
                return;
            }
            VIGIADOS.add(chave(p.dim, p.cx, p.cz));
            Chunk c = cps.loadChunk(p.cx, p.cz);
            String achado = "NENHUMA (sem bau no ponto fixo)";
            String valor = null;
            TileEntity te = c == null ? null : w.getTileEntity(x, y, z);
            if (te instanceof TileEntityChest) {
                ItemStack st = ((TileEntityChest) te).getStackInSlot(0);
                if (st == null) {
                    achado = "NENHUMA (bau vazio)";
                } else {
                    String nome = st.getDisplayName();
                    valor = InjecaoMarca.valorDe(p.cx, p.cz, nome);
                    achado = valor != null ? valor : "NENHUMA (item de outro nome: '" + nome + "')";
                }
            }
            InjecaoPorta.contar(valor == null ? "ler.sem_marca" : "ler.valor." + valor);
            InjecaoPorta.registrar("ler: " + onde + ": " + estado + "; marca = " + achado
                    + (carregado ? "  [o dado veio da MEMORIA: o chunk nunca descarregou, entao nao diz o que esta no disco]" : "  [o dado veio do disco ou da copia em voo da fila de gravacao]"));
            return;
        }
        // marcar
        String valor = p.opc.get("valor");
        VIGIADOS.add(chave(p.dim, p.cx, p.cz));
        Chunk c = cps.loadChunk(p.cx, p.cz);
        if (c == null) {
            recusar(p, "loadChunk devolveu null");
            return;
        }
        if (w.getBlock(x, y, z) != Blocks.chest) {
            if (!w.isAirBlock(x, y, z)) {
                recusar(p, "o ponto fixo (" + x + ", " + y + ", " + z + ") tem outro bloco; nao sobrescrevo");
                return;
            }
            w.setBlock(x, y, z, Blocks.chest);
        }
        TileEntity te = w.getTileEntity(x, y, z);
        if (!(te instanceof TileEntityChest)) {
            recusar(p, "o bau do ponto fixo nao tem tile entity de bau");
            return;
        }
        String nome = InjecaoMarca.nome(p.cx, p.cz, valor);
        ((TileEntityChest) te).setInventorySlotContents(0, new ItemStack(Items.paper).setStackDisplayName(nome));
        te.markDirty();
        c.isModified = true;
        InjecaoPorta.contar("marcar.feito");
        InjecaoPorta.registrar("marcar: " + onde + ": " + estado + "; marca '" + nome + "' em (" + x + ", " + y + ", " + z + "), chunk marcado como modificado"
                + (!carregado && !disco ? " [chunk NOVO: o terreno foi gerado para receber a marca]" : ""));
    }

    static void executar(final ComandoInjecao.Pedido p) {
        InjecaoPorta.registrar("a principal executa o pedido: " + p);
        WorldServer w = DimensionManager.getWorld(p.dim);
        if (w == null && p.dim != 0 && p.sim("abrir", false)) {
            // mundo descarregado: abre de novo como um plugin (Multiverse) ou um mod faria, so aqui na principal
            InjecaoPorta.registrar("abrir: o mundo " + p.dim + " nao esta carregado; DimensionManager.initDimension(" + p.dim + ")");
            DimensionManager.initDimension(p.dim);
            w = DimensionManager.getWorld(p.dim);
            if (w == null) {
                recusar(p, "initDimension nao abriu o mundo (provedor nao registrado, mundo desligado no cauldron.yml ou tipo de mundo sem hotload)");
                return;
            }
            InjecaoPorta.contar("abrir.feito");
        }
        if (w == null) {
            recusar(p, "mundo nao carregado (use abrir=sim em marcar/ler para abrir um mundo descarregado)");
            return;
        }
        ChunkProviderServer cps = w.theChunkProviderServer;
        String t = p.tipo;
        if (t.equals("dimensao")) {
            if (w.playerEntities.size() > 0) {
                recusar(p, "ha jogador no mundo (o descarregamento e recusado pelo servidor)");
                return;
            }
            if (DimensionManager.shouldLoadSpawn(p.dim)) {
                recusar(p, "o mundo mantem o spawn carregado (keepLoaded): DimensionManager.unloadWorld nao o descarrega");
                return;
            }
            int marcados = 0;
            for (Object o : new ArrayList<Object>(cps.loadedChunks)) {
                if (o instanceof Chunk) {
                    ((Chunk) o).isModified = true;
                    marcados++;
                }
            }
            InjecaoPorta.contar("dimensao." + p.dim + ".pedida");
            if (marcados == 0) {
                InjecaoPorta.contar("dimensao." + p.dim + ".sem_chunk");
            }
            InjecaoPorta.registrar("dimensao " + p.dim + ": " + marcados + " chunk(s) carregado(s) marcado(s) como modificado(s)"
                    + (marcados == 0 ? " (NAO PROVA NADA: sem chunk carregado nenhuma gravacao cai na regra; use 'injetar marcar <cx> <cz> <valor> mundo=" + p.dim + " abrir=sim' antes)" : "")
                    + "; pedindo DimensionManager.unloadWorld (o servidor descarrega depois do tick dos mundos)");
            DimensionManager.unloadWorld(p.dim);
            DIM_PRAZO.put(Integer.valueOf(p.dim), Long.valueOf(TICK_TOTAL + DIM_PRAZO_TICKS));
            return;
        }
        if (t.equals("marcar") || t.equals("ler") || t.equals("descarregar")) {
            marcador(p, w, cps);
            return;
        }
        if (t.equals("salvar")) {
            InjecaoPorta.contar("salvar.pedido");
            long t0 = System.nanoTime();
            w.saveChunkData(); // a mesma chamada de um plugin (ou do CommandSaveAll): esvazia a fila de gravacao pendente NA thread principal
            InjecaoPorta.contar("salvar.feito");
            InjecaoPorta.registrar("salvar: a principal chamou WorldServer.saveChunkData() do mundo " + p.dim + " (segundo gravador) e voltou em " + (System.nanoTime() - t0) / 1000000L + " ms");
            return;
        }
        if (t.equals("duplo") || t.equals("regenerar")) {
            VIGIADOS.add(chave(p.dim, p.cx, p.cz));
            if (t.equals("duplo")) {
                if (cps.chunkExists(p.cx, p.cz)) {
                    recusar(p, "o chunk ja esta carregado");
                    return;
                }
                if (!noDisco(w, p.cx, p.cz)) {
                    recusar(p, "o chunk nao esta no disco (a fila assincrona so serve a chunk ja gerado)");
                    return;
                }
                Chunk r = cps.loadChunk(p.cx, p.cz, new Runnable() {
                    @Override
                    public void run() {
                        InjecaoPorta.contar("duplo.callback");
                        InjecaoPorta.registrar("duplo: o callback da fila assincrona de (" + p.cx + ", " + p.cz + ") rodou (a publicacao da fila terminou)");
                    }
                });
                InjecaoPorta.registrar("duplo: carga assincrona de (" + p.cx + ", " + p.cz + ") na fila (devolveu " + (r == null ? "null: na fila" : id(r)) + "); agora CraftWorld.loadChunk(x,z,false)");
                boolean b = w.getWorld().loadChunk(p.cx, p.cz, false);
                InjecaoPorta.contar("duplo.feito");
                InjecaoPorta.registrar("duplo: CraftWorld.loadChunk(x,z,false) devolveu " + b + "; a fila ainda vai publicar o seu objeto no proximo tick");
            } else {
                boolean b = w.getWorld().regenerateChunk(p.cx, p.cz);
                InjecaoPorta.contar("regenerar.feito");
                InjecaoPorta.registrar("regenerar: CraftWorld.regenerateChunk(" + p.cx + ", " + p.cz + ") devolveu " + b);
            }
            return;
        }
        if (t.startsWith("carregar_")) {
            String que = t.substring("carregar_".length());
            boolean etapa2 = que.equals("etapa2");
            boolean disco = noDisco(w, p.cx, p.cz);
            if (cps.chunkExists(p.cx, p.cz)) {
                recusar(p, "o chunk ja esta carregado");
                return;
            }
            if (etapa2 && !disco) {
                recusar(p, "etapa 2 so existe para chunk no disco (este nao esta)");
                return;
            }
            if (!etapa2 && disco) {
                recusar(p, "geracao e populacao so para chunk novo (este ja esta no disco)");
                return;
            }
            VIGIADOS.add(chave(p.dim, p.cx, p.cz));
            boolean populacao = que.endsWith("populacao");
            if (populacao) {
                // a populacao de (x,z) corre quando os vizinhos (x+1,z), (x,z+1) e (x+1,z+1) estao carregados
                cps.loadChunk(p.cx, p.cz);
                cps.loadChunk(p.cx + 1, p.cz);
                cps.loadChunk(p.cx, p.cz + 1);
                cps.loadChunk(p.cx + 1, p.cz + 1);
            } else {
                cps.loadChunk(p.cx, p.cz);
            }
            InjecaoPorta.registrar(t + ": a principal terminou de pedir (" + p.cx + ", " + p.cz + ")");
            return;
        }
        if (t.startsWith("thread_") || t.equals("excecao_es")) {
            String tipo = t.equals("excecao_es") ? "sem_trava" : t.substring("thread_".length());
            long ms = p.numero("ms", tipo.equals("future") ? 1000L : tipo.equals("laco") ? 200L : tipo.equals("sem_trava") ? 0L : 3000L);
            long limite = p.numero("limite", 5000L);
            int n = (int) p.numero("n", 20L);
            Object pm = tipo.equals("monitor_pm") ? org.bukkit.Bukkit.getPluginManager() : null;
            String r = InjecaoThreads.iniciar(tipo, CARGA, p.dim, p.cx, p.cz, ms, limite, n,
                    t.equals("excecao_es") ? "Chunk I/O Executor Thread-teste-" : "porta-teste-fora-", pm);
            if (r != null) {
                recusar(p, r);
            } else if (t.equals("excecao_es")) {
                InjecaoPorta.contar("excecao.es");
            }
            return;
        }
        recusar(p, "pedido desconhecido");
    }
}
