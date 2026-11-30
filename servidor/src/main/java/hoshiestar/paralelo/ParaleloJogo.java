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

import hoshiestar.api.Log;
import hoshiestar.orcamento.Nucleo;
import hoshiestar.orcamento.Orcamento;
import net.minecraft.crash.CrashReport;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ChunkCoordinates;
import net.minecraft.util.ReportedException;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.ChunkProviderServer;

import java.util.List;

/**
 * O modo {@code paralelo} no jogo (plano do Degrau B, passo 6): o {@link Jogo} de verdade, a {@link FaseParalela} do
 * servidor, o tick de um tile numa thread de regiao, a ponte das guardas ativas e os {@code injetar} de teste.
 *
 * <p><b>Thread de regiao.</b> O que roda numa thread de regiao e so: {@link #TICADOR} (reconferencia e
 * {@code updateEntity}), as guardas ({@link #guarda}, {@link #leitura}, {@link #loteParaAdiar}) e, por elas,
 * {@link FaseParalela} e {@link Delegados}. Nenhum desses caminhos le ou escreve o contexto da thread do servidor
 * ({@code GanchosParalelo.loteDaVez}, {@code Guardas.regiaoAberta}/{@code loteAberto}, {@code Registro.tileDaVez}, as fotos
 * por tile, o cache de regiao de {@code GanchosParalelo}, o {@code Painel}) nem chama {@code Marcas}: o contexto da thread
 * de regiao e o lote dela (revisao do passo 4, m10). Conferido no {@code TesteParaleloBytecode}.
 */
final class ParaleloJogo {

    private ParaleloJogo() {
    }

    /** O mundo da fase deste tick (so a thread do servidor escreve; a foto dos invariantes le na mesma thread). */
    private static World mundoDaFase;

    /**
     * Uma parada vinda de outra thread esta em curso (o gancho de desligamento da JVM, ou o vigia do Spigot). Nessa hora o
     * sistema de log (log4j) tem o proprio gancho de desligamento e pode ja ter parado de escrever, e a saida de erro do
     * Java esta redirecionada para ele: a lista de regioes suspeitas se perderia. Com esta bandeira ligada cada linha da
     * fase vai TAMBEM direto para a saida de erro do processo (o console de verdade), como o recurso de parada faz.
     */
    private static volatile boolean paradaDeFora;
    private static final java.io.PrintStream CRU = new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true);

    private static void direto(String linha) {
        if (!paradaDeFora) {
            return;
        }
        try {
            CRU.println("[Hoshiestar] [paralelo] [direto] [" + Thread.currentThread().getName() + "] " + linha);
        } catch (Throwable t) {
            // o aviso direto nunca atrapalha a parada
        }
    }

    static final Jogo JOGO = new Jogo() {
        @Override
        public void log(String linha) {
            direto(linha);
            Log.aviso(linha);
        }

        @Override
        public void erro(String linha, Throwable causa) {
            direto(linha);
            Log.erro(linha, causa);
        }

        /** O mesmo objeto do {@code synchronized (this)} do {@code SimplePluginManager.callEvent}. */
        @Override
        public Object monitorDePlugins() {
            org.bukkit.Server s = org.bukkit.Bukkit.getServer();
            Object pm = s == null ? null : s.getPluginManager();
            return pm instanceof org.bukkit.plugin.SimplePluginManager ? pm : null;
        }

        @Override
        public void fecharVezDoOrcamento() {
            if (Orcamento.LIGADO) {
                hoshiestar.orcamento.GanchosOrcamento.fimLaco();
            }
        }

        @Override
        public void tempoDoLote(int regiao, long ns) {
            Nucleo n = Orcamento.nucleo();
            if (n != null) {
                n.tempoDeLote(regiao, ns);
            }
        }

        @Override
        public void fotografar(Invariantes.Foto foto) {
            GanchosParalelo.foto(mundoDaFase, foto);
        }

        @Override
        public void marcarVigia(Object marca) {
            hoshiestar.vigia.Marcas.tile(marca);
        }

        @Override
        public boolean ehThreadPrimaria() {
            return org.bukkit.Bukkit.getServer() != null && org.bukkit.Bukkit.isPrimaryThread();
        }
    };

    // ---- a fase do servidor

    /**
     * A fase do servidor: criada na primeira abertura (thread do servidor), com {@code paralelo.threads} e
     * {@code paralelo.aviso_espera_s}, e instalada para as guardas. As threads de regiao nascem na primeira fase.
     */
    static FaseParalela fase() {
        FaseParalela f = FaseParalela.atual;
        if (f == null) {
            Parametros p = Paralelo.parametros();
            precarregar();
            f = new FaseParalela(JOGO, p.threads, p.avisoEsperaS * 1000000000L);
            f.contarCriacaoComoEscritaDeFora(); // Hoshiestar (revisao da correcao do I1, m-C): antes de publicar
            FaseParalela.atual = f;
        }
        return f;
    }

    /** Carrega, na thread do servidor, as classes que uma thread de regiao usaria pela primeira vez no meio de um tile. */
    private static void precarregar() {
        try {
            Delegados.classes();
            GanchosAdiados.precarregar();
            GanchosEventos.precarregar();
            Class.forName(FaseParalela.Delegada.class.getName());
            Class.forName(Pedido.class.getName());
        } catch (Throwable t) {
            Log.erro("paralelo: erro ao carregar as classes das guardas ativas antes da primeira fase", t);
        }
    }

    /** {@code abrir} (antes do laco de tiles): abre a fase deste tick. Falso = sem fase neste tick (motivo em {@link #motivo}). */
    static boolean abrir(World w, final hoshiestar.regioes.Mapa m, final int dimIdx) {
        mundoDaFase = w;
        FaseParalela.Regioes regioes = m == null || dimIdx < 0 ? null : new FaseParalela.Regioes() {
            @Override
            public int regiaoDaSecao(int secX, int secZ) {
                return m.regiaoDaChave(hoshiestar.regioes.MapaSecoes.chave(dimIdx, secX, secZ)); // o Mapa e imutavel
            }
        };
        return fase().abrir(w, regioes, Paralelo.parametros().leituraAmostra, Congelar.TESTE);
    }

    static String motivo() {
        FaseParalela f = FaseParalela.atual;
        return f == null ? null : f.motivo();
    }

    /** Antes de publicar: o custo (ordem de pega) e a espera de teste de cada lote, lidos do orcamento na thread do servidor. */
    static void preparar(List<Lote> lotes) {
        Nucleo n = Orcamento.nucleo();
        if (n == null) {
            return;
        }
        for (Lote l : lotes) {
            l.orcamento(n.custoDaRegiaoNs(l.regiao), (long) (n.esperaDeTesteMs(l.regiao) * 1e6));
        }
    }

    /** Fim do tick da fase (num {@code finally}): JUNCAO ou MONTANDO volta a FECHADA. */
    static void fechar() {
        FaseParalela f = FaseParalela.atual;
        if (f != null) {
            f.fechar();
        }
        mundoDaFase = null;
    }

    /** Thread do servidor: o sinal que a fase levantou (espera acima do aviso, thread de E/S de chunks numa guarda), ou null. */
    static String tirarSinal() {
        FaseParalela f = FaseParalela.atual;
        return f == null ? null : f.tirarSinal();
    }

    // ---- guardas ativas (qualquer thread, so com Guardas.fase == RODANDO)

    /** Guarda de operacao com posicao. Verdadeiro = o patch delega (segunda chamada, em {@link Delegados}). */
    static boolean guarda(Guardas.Op op, World w, int x, int z) {
        FaseParalela f = FaseParalela.atual;
        return f != null && f.guarda(op, w, true, x, z, false) == FaseParalela.DELEGA;
    }

    /** Guarda de operacao sem posicao (lista de tiles, salvamento). */
    static boolean guardaSemPosicao(Guardas.Op op, Object w) {
        FaseParalela f = FaseParalela.atual;
        return f != null && f.guarda(op, w, false, 0, 0, false) == FaseParalela.DELEGA;
    }

    /** Guarda de leitura (amostrada). Verdadeiro = leitura fora do dono: o patch delega. */
    static boolean leitura(Guardas.Op op, World w, int x, int z) {
        FaseParalela f = FaseParalela.atual;
        return f != null && f.leituraForaDoDono(op, w, x, z);
    }

    /** Guarda de operacao adiada: o lote em que a thread de regiao anota, ou null (roda na hora, pelo metodo original). */
    static Lote loteParaAdiar(Guardas.Op op, World w, int x, int z) {
        FaseParalela f = FaseParalela.atual;
        if (f == null) {
            return null;
        }
        return f.guarda(op, w, true, x, z, false) == FaseParalela.ADIA ? f.loteDaThread() : null;
    }

    // ---- parada do servidor

    /**
     * Comeco de {@code MinecraftServer.stopServer} (MS:561), antes de os plugins serem desligados e de qualquer
     * salvamento. Qualquer thread. Nunca lanca. Sem fase criada (modo sombra, sombra_ordenada, ou paralelo sem nenhum
     * tick): nada.
     */
    static void antesDeParar() {
        FaseParalela f = FaseParalela.atual;
        if (f == null) {
            return;
        }
        Barreira b = f.barreira();
        if (b != null && b.estado() == Fase.Estado.RODANDO && Thread.currentThread() != Guardas.servidor) {
            paradaDeFora = true; // o log4j pode ja ter parado: as linhas da parada vao tambem direto para o console
        }
        List<String> suspeitas = f.parar(FaseParalela.PRAZO_DA_PARADA_NS);
        if (paradaDeFora) {
            direto("parada: " + FaseParalela.ultimaParada + ". O servidor segue e salva.");
        }
    }

    // ---- o tick de um tile de lote

    /**
     * O ticador dos lotes do modo paralelo. Numa thread de regiao: so a reconferencia (feita pelo {@link Lote}, com
     * {@link #vivo}) e o {@code updateEntity}. Na thread do servidor (o resto de um lote em serie, na juncao): como
     * qualquer tile em serie, com a marca do vigia.
     */
    static final Lote.Ticador TICADOR = new Lote.Ticador() {
        @Override
        public boolean vivo(Object o, boolean serie) {
            return OrdenadaJogo.TICADOR.vivo(o, serie);
        }

        @Override
        public void ticar(Object o) throws Throwable {
            TileEntity te = (TileEntity) o;
            if (Thread.currentThread() instanceof ThreadRegiao) {
                if (Injecao.algumNoLote()) {
                    injetar(te); // so com -Dhoshiestar.paralelo.teste=true
                }
                te.updateEntity(); // o tick do tile na thread de regiao: uma excecao daqui sobe para o lote (plano, secao 9)
                return;
            }
            hoshiestar.vigia.Marcas.tile(te);
            te.updateEntity();
        }

        @Override
        public String descrever(Object o) {
            return OrdenadaJogo.TICADOR.descrever(o);
        }
    };

    // ---- teste: injetar erro, escrever, carregar, dormir (dentro de um tile de lote, na thread de regiao)

    private static void injetar(TileEntity te) throws Throwable {
        String onde = OrdenadaJogo.TICADOR.descrever(te) + ", thread '" + Thread.currentThread().getName() + "'";
        long ms = Injecao.tirar(Injecao.DORMIR);
        if (ms != 0L) {
            Injecao.ultimo = "dormir " + ms + " ms em " + onde;
            Log.aviso("paralelo (teste): injetar dormir: o tile " + onde + " dorme " + ms + " ms dentro do lote (a barreira despeja as"
                    + " pilhas a cada fatia; ninguem e interrompido)");
            final long fim = System.nanoTime() + ms * 1000000L;
            boolean interrompida = false;
            for (long falta = fim - System.nanoTime(); falta > 0L; falta = fim - System.nanoTime()) {
                try {
                    Thread.sleep(Math.max(1L, falta / 1000000L));
                } catch (InterruptedException e) {
                    interrompida = true; // o sono continua: o nucleo nunca interrompe uma thread de regiao
                }
            }
            if (interrompida) {
                Thread.currentThread().interrupt();
            }
            Log.aviso("paralelo (teste): injetar dormir: o tile " + onde + " acordou");
        }
        long preso = Injecao.tirar(Injecao.PRENDER);
        if (preso != 0L) {
            prender(te, onde, preso);
        }
        if (Injecao.tirar(Injecao.ESCREVER) != 0L) {
            escrever(te, onde);
        }
        if (Injecao.tirar(Injecao.CARREGAR) != 0L) {
            carregar(te, onde);
        }
        if (Injecao.tirar(Injecao.ERRO) != 0L) {
            Injecao.ultimo = "erro em " + onde;
            throw new IllegalStateException("hoshie paralelo injetar erro: excecao de proposito no tile " + onde);
        }
    }

    /**
     * Escreve num bloco de OUTRA regiao, pelo metodo do jogo ({@code setBlockMetadataWithNotify}): a guarda manda delegar.
     * O valor escrito e o metadado que ja esta la, lido antes por um metodo sem guarda: o mundo nao muda.
     */
    private static void escrever(TileEntity te, String onde) {
        World w = te.getWorldObj();
        FaseParalela f = FaseParalela.atual;
        Lote l = f == null ? null : f.loteDaThread();
        if (w == null || l == null || !(w instanceof WorldServer)) {
            Injecao.ultimo = "escrever: sem mundo ou sem lote em " + onde;
            return;
        }
        ChunkProviderServer cps = ((WorldServer) w).theChunkProviderServer;
        ChunkCoordinates sp = w.getSpawnPoint();
        int[][] cand = {{sp.posX, sp.posY, sp.posZ}, {te.xCoord + 2048, te.yCoord, te.zCoord}, {te.xCoord - 2048, te.yCoord, te.zCoord},
            {te.xCoord, te.yCoord, te.zCoord + 2048}};
        for (int[] c : cand) {
            int y = Math.max(1, Math.min(255, c[1]));
            if (!cps.chunkExists(c[0] >> 4, c[2] >> 4) || GanchosParalelo.regiaoSemCache(c[0], c[2]) == l.regiao) {
                continue;
            }
            int meta = w.getBlockMetadata(c[0], y, c[2]);
            Log.aviso("paralelo (teste): injetar escrever: o tile " + onde + " (regiao " + l.regiao + ") escreve o metadado " + meta
                    + " em (" + c[0] + ", " + y + ", " + c[2] + "), regiao " + GanchosParalelo.regiaoSemCache(c[0], c[2])
                    + " (o mesmo valor que ja esta la: o mundo nao muda)");
            boolean mudou = w.setBlockMetadataWithNotify(c[0], y, c[2], meta, 4);
            Injecao.ultimo = "escrever em (" + c[0] + ", " + y + ", " + c[2] + ") por " + onde + "; o metodo devolveu " + mudou;
            Log.aviso("paralelo (teste): injetar escrever: o metodo voltou para a thread de regiao com " + mudou);
            return;
        }
        Injecao.ultimo = "escrever: nenhum bloco carregado de outra regiao achado para " + onde;
        Log.aviso("paralelo (teste): injetar escrever: " + Injecao.ultimo);
    }

    /** A operacao do {@code injetar prender}: dorme na thread em que roda (a do servidor, atendendo o pedido). */
    static final class OpPresa implements Operacao<Void> {
        final long ms;
        final String onde;

        OpPresa(long ms, String onde) {
            this.ms = ms;
            this.onde = onde;
        }

        @Override
        public Void rodar() {
            Log.aviso("paralelo (teste): injetar prender: a operacao delegada pedida por " + onde + " roda na thread '"
                    + Thread.currentThread().getName() + "' e fica presa " + ms + " ms");
            final long fim = System.nanoTime() + ms * 1000000L;
            boolean interrompida = false;
            for (long falta = fim - System.nanoTime(); falta > 0L; falta = fim - System.nanoTime()) {
                try {
                    Thread.sleep(Math.max(1L, falta / 1000000L));
                } catch (InterruptedException e) {
                    interrompida = true; // continua presa
                }
            }
            if (interrompida) {
                Thread.currentThread().interrupt();
            }
            Log.aviso("paralelo (teste): injetar prender: a operacao delegada pedida por " + onde + " voltou");
            return null;
        }
    }

    /**
     * Teste {@code injetar prender} (revisao do passo 6, I2): um pedido delegado, como o de uma carga de chunk 40 chunks ao
     * lado, cuja operacao nao mexe no mundo e fica presa {@code ms} na thread do servidor (o "stall" do D-21 dentro de uma
     * operacao delegada). Serve para a parada vinda de outra thread com a thread do servidor presa num atendimento.
     */
    private static void prender(TileEntity te, String onde, long ms) {
        FaseParalela f = FaseParalela.atual;
        if (f == null || f.loteDaThread() == null) {
            Injecao.ultimo = "prender: sem fase ou sem lote em " + onde;
            return;
        }
        Injecao.ultimo = "prender " + ms + " ms pedido por " + onde;
        Log.aviso("paralelo (teste): injetar prender: o tile " + onde + " faz um pedido delegado cuja operacao fica presa " + ms
                + " ms na thread do servidor");
        f.delegar(Guardas.Op.CARGA_CHUNK, te.getWorldObj(), true, te.xCoord + 640, te.zCoord, new OpPresa(ms, onde));
        Log.aviso("paralelo (teste): injetar prender: o pedido voltou para a thread de regiao");
    }

    /** Pede a carga de um chunk NAO carregado, longe da regiao, pelo metodo do jogo ({@code loadChunk}): a guarda manda delegar. */
    private static void carregar(TileEntity te, String onde) {
        World w = te.getWorldObj();
        if (!(w instanceof WorldServer)) {
            Injecao.ultimo = "carregar: sem mundo em " + onde;
            return;
        }
        ChunkProviderServer cps = ((WorldServer) w).theChunkProviderServer;
        int cx0 = te.xCoord >> 4, cz0 = te.zCoord >> 4;
        for (int d = 40; d < 72; d++) {
            int cx = cx0 + d, cz = cz0;
            if (cps.chunkExists(cx, cz)) {
                continue;
            }
            Log.aviso("paralelo (teste): injetar carregar: o tile " + onde + " pede a carga do chunk (" + cx + ", " + cz + "), nao carregado");
            Object c = cps.loadChunk(cx, cz);
            Injecao.ultimo = "carregar o chunk (" + cx + ", " + cz + ") por " + onde + "; o metodo devolveu " + (c == null ? "null" : "um chunk")
                    + "; carregado agora: " + cps.chunkExists(cx, cz);
            Log.aviso("paralelo (teste): injetar carregar: " + Injecao.ultimo);
            return;
        }
        Injecao.ultimo = "carregar: nenhum chunk descarregado achado perto de " + onde;
        Log.aviso("paralelo (teste): injetar carregar: " + Injecao.ultimo);
    }

    /**
     * Teste {@code injetar erro_serie}: a excecao de um tile EM SERIE com lotes ja montados (plano, secao 2: o fluxo sai do
     * laco sem passar pela fase; a fase fica em MONTANDO). Lancada da linha do despacho, fora do {@code try} do laco, com o
     * mesmo tipo que o {@code catch} do laco lancaria ({@code ReportedException} "Ticking block entity"): o ramo
     * {@code removeErroringTileEntities} do Forge nao a engole.
     */
    static RuntimeException erroSerie(TileEntity te, String quando) {
        String texto = "hoshie paralelo injetar erro_serie: excecao de proposito " + quando + " (lotes ja montados; a fase fica em MONTANDO)";
        Injecao.ultimo = texto;
        Log.aviso("paralelo (teste): " + texto);
        IllegalStateException causa = new IllegalStateException(texto);
        try {
            CrashReport cr = CrashReport.makeCrashReport(causa, "Ticking block entity");
            if (te != null) {
                te.func_145828_a(cr.makeCategory("Block entity being ticked"));
            }
            return new ReportedException(cr);
        } catch (Throwable t) {
            return causa; // sem crash-report (fora do jogo): a excecao sai assim mesmo
        }
    }
}
