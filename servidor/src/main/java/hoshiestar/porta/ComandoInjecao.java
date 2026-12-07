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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * O texto e a leitura de {@code hoshie porta injetar <tipo> [args]} (Degrau C, passo 2), no estilo de
 * {@code hoshiestar.paralelo.Injecao}: o comando (qualquer thread) so ANOTA (regra de gravacao, alvo armado ou pedido na
 * fila); a thread certa executa: a File IO Thread (gancho de {@code RegionFile.write}), a thread que roda o evento
 * (ouvintes do Forge) ou a principal, no comeco do proximo tick ({@code InjecaoJogo}). O resultado vai para o log e para
 * {@code hoshie porta estado}. Sem {@code -Dhoshiestar.porta.teste=true} o comando responde que nao existe. Nao cita o
 * Minecraft.
 */
public final class ComandoInjecao {

    /** Um pedido para a thread principal (tirado no comeco do tick por {@code InjecaoJogo}). */
    public static final class Pedido {
        public final String tipo;
        public final int dim, cx, cz;
        public final Map<String, String> opc;

        Pedido(String tipo, int dim, int cx, int cz, Map<String, String> opc) {
            this.tipo = tipo;
            this.dim = dim;
            this.cx = cx;
            this.cz = cz;
            this.opc = opc;
        }

        public long numero(String chave, long padrao) {
            String v = opc.get(chave);
            if (v == null) {
                return padrao;
            }
            try {
                return Long.parseLong(v);
            } catch (NumberFormatException e) {
                return padrao;
            }
        }

        public boolean sim(String chave, boolean padrao) {
            String v = opc.get(chave);
            return v == null ? padrao : v.equals("sim") || v.equals("true");
        }

        @Override
        public String toString() {
            return tipo + " mundo " + dim + " chunk (" + cx + ", " + cz + ") " + opc;
        }
    }

    private static final ConcurrentLinkedQueue<Pedido> FILA = new ConcurrentLinkedQueue<Pedido>();

    private ComandoInjecao() {
    }

    /** Thread principal: tira o proximo pedido, ou null. */
    public static Pedido tirar() {
        return FILA.poll();
    }

    public static boolean haPedido() {
        return !FILA.isEmpty();
    }

    static void esvaziar() {
        FILA.clear();
    }

    public static String uso() {
        return "injetar <tipo> ...  (so com -D" + InjecaoPorta.PROPRIEDADE + "=true). Coordenadas = chunk (cx cz), '*' = todos; opcoes chave=valor (mundo=N, vezes=N|sempre).\n"
                + "  gravar io|runtime <cx> <cz> [mundo= vezes=]        falha DENTRO do try de RegionFile.write (io cai no catch do RF; runtime cai em ACL:275)\n"
                + "  lenta <cx> <cz> ms=<ms> [depois=io|runtime|nada]   gravacao lenta (a versao 1 fica em voo) e, depois, falha\n"
                + "  nbt <cx> <cz> [vezes=]                              erro de NBT na gravacao (texto longo demais no NBT salvo); padrao vezes=sempre (todo salvamento do chunk leva o veneno)\n"
                + "  aninhado etapa2|geracao|populacao <cx> <cz> [disparar=sim|nao]   pede o mesmo chunk de dentro da etapa 2 / da geracao / da populacao\n"
                + "  duplo <cx> <cz>                                     publicacao dupla: fila assincrona + CraftWorld.loadChunk(x,z,false)\n"
                + "  regenerar <cx> <cz>                                 CraftWorld.regenerateChunk (publica por cima; APAGA o chunk de teste)\n"
                + "  thread sem_trava|monitor|monitor_pm|trava|future|laco <cx> <cz> [ms= limite= n=]   thread de fora pedindo carga\n"
                + "  excecao parada|es <cx> <cz>                         (a) es = thread 'Chunk I/O Executor Thread-teste-N' pede carga; (b) = 'thread monitor_pm'; (c) parada = a thread da parada pede carga\n"
                + "  dimensao <mundo>                                    descarrega o mundo (nao 0) com a gravacao falhando sempre; PRECISA de chunk carregado nele (use 'marcar ... abrir=sim') e de mundo sem keepLoaded; a regra sai sozinha quando o mundo descarrega\n"
                + "  marcar <cx> <cz> <valor> [mundo= abrir=sim]         poe/troca o marcador do chunk (bau em x=cx*16+8, y=250, z=cz*16+8 com um papel 'hoshie-marca-<cx>-<cz>-<valor>') e marca o chunk como modificado; abrir=sim abre o mundo (nao 0) se estiver descarregado\n"
                + "  descarregar <cx> <cz> [mundo=]                      pede o descarregamento do chunk (CPS.unloadChunksIfNotNearSpawn); so desce fora da area do spawn\n"
                + "  ler <cx> <cz> [mundo= abrir=sim]                    le o marcador do chunk e diz se ele estava carregado (memoria) ou veio do disco; nao gera terreno e nao marca o chunk\n"
                + "  erro terreno|populacao <cx> <cz> [disparar=sim|nao] erro no gerador de terreno / na populacao do chunk (derruba o servidor de teste)\n"
                + "  salvar [mundo=N]                                    a principal chama WorldServer.saveChunkData (2o gravador, como um plugin); combine com 'lenta' (v1 em voo)\n"
                + "  limpar                                              tira regras, alvos e cenario";
    }

    /** {@code args} = o que vem DEPOIS de "injetar". Funcao sobre os argumentos; so anota. */
    public static String[] executar(String[] args) {
        List<String> o = new ArrayList<String>();
        if (!InjecaoPorta.TESTE) {
            o.add("porta injetar: nao existe (so com -D" + InjecaoPorta.PROPRIEDADE + "=true)");
            return o.toArray(new String[0]);
        }
        try {
            o.add(executarTeste(args));
        } catch (RuntimeException e) {
            o.add("erro no comando: " + e);
        }
        for (String s : InjecaoPorta.linhasDeEstado()) {
            o.add(s);
        }
        return o.toArray(new String[0]);
    }

    private static String executarTeste(String[] args) {
        if (args.length == 0) {
            return uso();
        }
        String tipo = args[0].toLowerCase(Locale.ROOT);
        List<String> pos = new ArrayList<String>();
        Map<String, String> opc = new HashMap<String, String>();
        for (int i = 1; i < args.length; i++) {
            int ig = args[i].indexOf('=');
            if (ig > 0) {
                opc.put(args[i].substring(0, ig).toLowerCase(Locale.ROOT), args[i].substring(ig + 1).toLowerCase(Locale.ROOT));
            } else {
                pos.add(args[i].toLowerCase(Locale.ROOT));
            }
        }
        int dim = 0;
        if (opc.containsKey("mundo")) {
            Integer d = inteiro(opc.get("mundo"));
            if (d == null) {
                return "mundo= precisa ser um numero";
            }
            dim = d;
        }
        int vezes = 1;
        if (opc.containsKey("vezes")) {
            if (opc.get("vezes").equals("sempre")) {
                vezes = -1;
            } else {
                Integer v = inteiro(opc.get("vezes"));
                if (v == null || v < 1) {
                    return "vezes= precisa ser um numero maior que 0, ou 'sempre'";
                }
                vezes = v;
            }
        }
        if (tipo.equals("limpar")) {
            InjecaoGravacao.limpar();
            InjecaoPorta.desarmarTudo();
            InjecaoThreads.limpar();
            esvaziar();
            return "injetar limpar: regras de gravacao, alvos armados, cenario de thread e fila tirados (contadores ficam)";
        }
        if (tipo.equals("salvar")) {
            FILA.add(new Pedido("salvar", dim, 0, 0, opc));
            return "injetar salvar: pedido anotado para o mundo " + dim + "; no proximo tick a principal chama WorldServer.saveChunkData (esvazia a fila de gravacao pendente NA PRINCIPAL = segundo gravador, como faria um plugin). "
                    + "Para o caso 'dois gravadores': arme 'injetar lenta <cx> <cz> ms=N' (a versao 1 fica em voo na File IO Thread, segurando o monitor do RegionFile), salve o chunk de novo (a versao 2 entra na fila pendente) e peca 'salvar'. "
                    + "Efeito de hoje: a principal tira a v2 da fila e tenta gravar; ela ESPERA o monitor do RegionFile ate a v1 acabar (a principal fica parada ate N ms). Efeito em jogo: nao verificado.";
        }
        if (tipo.equals("dimensao")) {
            Integer d = pos.isEmpty() ? null : inteiro(pos.get(0));
            if (d == null || d == 0) {
                return "uso: injetar dimensao <mundo>  (numero da dimensao, diferente de 0)";
            }
            String r = InjecaoGravacao.adicionar(d, InjecaoPorta.Alvo.QUALQUER, InjecaoPorta.Alvo.QUALQUER, InjecaoGravacao.Falha.IO, 0L, -1);
            if (r != null) {
                return r;
            }
            FILA.add(new Pedido("dimensao", d, 0, 0, opc));
            return "injetar dimensao: toda gravacao do mundo " + d + " falha com IOException (sempre); no proximo tick a principal marca os chunks carregados como modificados e pede o descarregamento do mundo."
                    + " O mundo precisa ter chunk carregado (senao nada cai na regra: o log avisa 'NAO PROVA NADA') e nao pode ter keepLoaded. A regra sai sozinha quando o mundo descarrega (ou em 200 ticks sem descarregar).";
        }
        if (tipo.equals("marcar") || tipo.equals("descarregar") || tipo.equals("ler")) {
            return comandoMarca(tipo, pos, opc, dim);
        }
        // os demais precisam do chunk
        String sub = null;
        if (tipo.equals("gravar") || tipo.equals("aninhado") || tipo.equals("thread") || tipo.equals("excecao") || tipo.equals("erro")) {
            if (pos.isEmpty()) {
                return uso();
            }
            sub = pos.remove(0);
        }
        if (pos.size() < 2) {
            return "faltam as coordenadas do chunk: <cx> <cz> (ou '*' '*' em gravar, lenta e nbt)";
        }
        boolean curinga = pos.get(0).equals("*") && pos.get(1).equals("*");
        Integer cxI = curinga ? Integer.valueOf(InjecaoPorta.Alvo.QUALQUER) : inteiro(pos.get(0));
        Integer czI = curinga ? Integer.valueOf(InjecaoPorta.Alvo.QUALQUER) : inteiro(pos.get(1));
        if (cxI == null || czI == null) {
            return "coordenadas precisam ser numeros inteiros (ou '*' '*')";
        }
        int cx = cxI, cz = czI;
        String ondeTxt = "mundo " + dim + ", chunk (" + (curinga ? "*" : cx) + ", " + (curinga ? "*" : cz) + ")";
        if (tipo.equals("gravar")) {
            InjecaoGravacao.Falha f = "io".equals(sub) ? InjecaoGravacao.Falha.IO : "runtime".equals(sub) ? InjecaoGravacao.Falha.RUNTIME : null;
            if (f == null) {
                return "uso: injetar gravar io|runtime <cx> <cz>";
            }
            String r = InjecaoGravacao.adicionar(dim, cx, cz, f, 0L, vezes);
            return r != null ? r : "injetar gravar " + sub + ": anotado para " + ondeTxt + ", " + (vezes < 0 ? "sempre" : vezes + " vez(es)")
                    + "; a thread que gravar o chunk (File IO Thread) falha dentro do try de RegionFile.write. Efeito de hoje: "
                    + (f == InjecaoGravacao.Falha.IO ? "so printStackTrace no RegionFile; o dado desta versao NAO chega ao disco e ninguem fica sabendo" : "cai no catch de ACL:275 (printStackTrace); o dado desta versao NAO chega ao disco");
        }
        if (tipo.equals("lenta")) {
            long ms = numero(opc.get("ms"), -1);
            String depois = opc.containsKey("depois") ? opc.get("depois") : "nada";
            InjecaoGravacao.Falha f = depois.equals("io") ? InjecaoGravacao.Falha.IO : depois.equals("runtime") ? InjecaoGravacao.Falha.RUNTIME
                    : depois.equals("nada") ? InjecaoGravacao.Falha.NENHUMA : null;
            if (ms < 1 || f == null) {
                return "uso: injetar lenta <cx> <cz> ms=<1.." + InjecaoGravacao.TETO_DORMIR_MS + "> [depois=io|runtime|nada]";
            }
            String r = InjecaoGravacao.adicionar(dim, cx, cz, f, ms, vezes);
            return r != null ? r : "injetar lenta: anotado para " + ondeTxt + ": a gravacao dorme " + ms + " ms (a versao em voo) e depois " + (f == InjecaoGravacao.Falha.NENHUMA ? "grava normalmente" : "falha com " + depois)
                    + ". Efeito de hoje: so uma File IO Thread grava, na ordem; uma segunda versao do chunk espera na fila pendente (nao ha corrida)."
                    + " Aviso: o monitor do RegionFile fica preso esse tempo (leitura do mesmo arquivo pela principal espera).";
        }
        if (tipo.equals("nbt")) {
            int vezesNbt = opc.containsKey("vezes") ? vezes : -1; // padrao: sempre (com vezes=1, um segundo salvamento do mesmo chunk, sem veneno, pode trocar a entrada na fila antes de a File IO Thread gravar)
            String r = InjecaoPorta.armar("nbt", dim, cx, cz, vezesNbt);
            return r != null ? r : "injetar nbt: anotado para " + ondeTxt + ", " + (vezesNbt < 0 ? "sempre" : vezesNbt + " vez(es)")
                    + ": o salvamento desse chunk leva um texto de 70000 caracteres no NBT; ao gravar, o writeUTF lanca (UTFDataFormatException). Efeito de hoje: cai no catch de ACL:275 e a versao se perde."
                    + " Com vezes=N pequeno o veneno pode nao chegar ao disco: a fila de gravacao guarda uma entrada por chunk e um salvamento seguinte (sem veneno) a troca; o log diz quantos salvamentos o alvo viu (nbt.saves_vistos)";
        }
        if (tipo.equals("aninhado")) {
            if (!("etapa2".equals(sub) || "geracao".equals(sub) || "populacao".equals(sub))) {
                return "uso: injetar aninhado etapa2|geracao|populacao <cx> <cz>";
            }
            if (curinga) {
                return "aninhado precisa de um chunk (sem '*')";
            }
            String r = InjecaoPorta.armar("aninhado_" + sub, dim, cx, cz, 1);
            if (r != null) {
                return r;
            }
            boolean disparar = !"nao".equals(opc.get("disparar"));
            if (disparar) {
                FILA.add(new Pedido("carregar_" + sub, dim, cx, cz, opc));
            }
            return "injetar aninhado " + sub + ": armado para " + ondeTxt + "; " + (disparar ? "no proximo tick a principal pede o chunk" : "a proxima carga desse chunk") + "; no evento " + ("etapa2".equals(sub) ? "ChunkDataEvent.Load (dentro de CIP.callStage2)" : "geracao".equals(sub) ? "ReplaceBiomeBlocks (terreno, antes de publicar)" : "PopulateChunkEvent.Pre (populacao)")
                    + " o ouvinte pede o MESMO chunk de novo (uma vez). Efeito de hoje: a segunda carga corre por dentro da primeira (sem trava, sem erro); veja as publicacoes (ChunkEvent.Load). O aviso 'already being loaded' do servidor so sai na GERACAO (CPS.originalLoadChunk); chunk que esta no disco (etapa 2) nao passa por la e nao da o aviso."
                    + ("etapa2".equals(sub) ? " Exige chunk no disco e descarregado." : " Exige chunk novo (fora do disco); so mundos cujo gerador posta o evento (gerador padrao do mundo 0).");
        }
        if (tipo.equals("duplo") || tipo.equals("regenerar")) {
            if (curinga) {
                return tipo + " precisa de um chunk (sem '*')";
            }
            FILA.add(new Pedido(tipo, dim, cx, cz, opc));
            return "injetar " + tipo + ": pedido anotado para " + ondeTxt + "; a principal executa no proximo tick. "
                    + ("duplo".equals(tipo) ? "Exige chunk no disco e descarregado: enfileira a carga assincrona e, no mesmo tick, chama CraftWorld.loadChunk(x,z,false). Efeito de hoje: o chunk e publicado duas vezes (dois objetos); veja os ChunkEvent.Load."
                    : "Efeito de hoje: o objeto velho e descarregado sem salvar e o novo e publicado por cima.");
        }
        if (tipo.equals("thread")) {
            boolean ok = false;
            for (String t : InjecaoThreads.TIPOS) {
                ok |= t.equals(sub);
            }
            if (!ok || curinga) {
                return "uso: injetar thread sem_trava|monitor|monitor_pm|trava|future|laco <cx> <cz> [ms= limite= n=]";
            }
            FILA.add(new Pedido("thread_" + sub, dim, cx, cz, opc));
            return "injetar thread " + sub + ": pedido anotado para " + ondeTxt + "; no proximo tick a principal inicia o cenario (thread de fora daemon, com prazo). Efeito esperado de hoje (nao visto em jogo; o fonte de CPS, World e Chunk nao tem trava de thread): a thread de fora carrega o chunk sozinha, sem esperar ninguem; se a carga lancar, vira thread.carga_falhou"
                    + ("sem_trava".equals(sub) || "future".equals(sub) ? "" : "; a principal espera o que a de fora segura")
                    + ("laco".equals(sub) ? ". 'laco' e so o GATILHO de 'prazo vencendo com a fase do B rodando' (tem de estar com paralelo.modo: paralelo); o efeito so faz sentido com a porta" : "") + ".";
        }
        if (tipo.equals("excecao")) {
            if ("parada".equals(sub)) {
                if (curinga) {
                    return "excecao parada precisa de um chunk";
                }
                String r = InjecaoPorta.armar("excecao_parada", dim, cx, cz, 1);
                return r != null ? r : "injetar excecao parada: armado para " + ondeTxt + "; no primeiro WorldEvent.Save depois que o servidor deixa de rodar (stop ou SIGTERM) a thread da parada pede a carga desse chunk. Efeito de hoje: a thread da parada carrega sozinha; veja o nome da thread no log";
            }
            if ("es".equals(sub)) {
                if (curinga) {
                    return "excecao es precisa de um chunk";
                }
                FILA.add(new Pedido("excecao_es", dim, cx, cz, opc));
                return "injetar excecao es: pedido anotado; no proximo tick nasce uma thread chamada 'Chunk I/O Executor Thread-teste-N' (o prefixo que o B reconhece) que pede a carga (simulada; a thread real do pool nao da para usar sem patch em CIP.callStage1)";
            }
            return "uso: injetar excecao parada|es <cx> <cz>   (a excecao (b) e 'injetar thread monitor_pm')";
        }
        if (tipo.equals("erro")) {
            if (!("terreno".equals(sub) || "populacao".equals(sub)) || curinga) {
                return "uso: injetar erro terreno|populacao <cx> <cz>";
            }
            String r = InjecaoPorta.armar("erro_" + sub, dim, cx, cz, 1);
            if (r != null) {
                return r;
            }
            boolean disparar = "sim".equals(opc.get("disparar"));
            if (disparar) {
                FILA.add(new Pedido("carregar_erro_" + sub, dim, cx, cz, opc));
            }
            return "injetar erro " + sub + ": armado para " + ondeTxt + (disparar ? "; no proximo tick a principal pede o chunk" : "; a proxima carga desse chunk (ou disparar=sim)")
                    + ". Efeito de hoje: RuntimeException no " + ("terreno".equals(sub) ? "ReplaceBiomeBlocks" : "PopulateChunkEvent.Pre") + "; " + ("terreno".equals(sub) ? "CPS.originalLoadChunk embrulha em ReportedException (Exception generating new chunk) e sobe: crash do servidor de teste" : "sobe por CPS.populate ate quem pediu: com disparar=sim a principal relanca o erro e o servidor de teste CAI")
                    + ". So mundos cujo gerador posta o evento.";
        }
        return "tipo desconhecido: " + tipo + "\n" + uso();
    }

    /** marcar <cx> <cz> <valor> | descarregar <cx> <cz> | ler <cx> <cz>: so anota o pedido para a principal. */
    private static String comandoMarca(String tipo, List<String> pos, Map<String, String> opc, int dim) {
        boolean marcar = tipo.equals("marcar");
        if (pos.size() < (marcar ? 3 : 2)) {
            return "uso: injetar " + tipo + " <cx> <cz>" + (marcar ? " <valor>" : "") + " [mundo=N]" + (tipo.equals("descarregar") ? "" : " [abrir=sim]");
        }
        Integer cxI = inteiro(pos.get(0));
        Integer czI = inteiro(pos.get(1));
        if (cxI == null || czI == null) {
            return "coordenadas precisam ser numeros inteiros (sem '*': " + tipo + " age num chunk so)";
        }
        if (marcar && !InjecaoMarca.valorValido(pos.get(2))) {
            return "valor invalido: use 1 a 24 letras minusculas, numeros ou '_' (ex.: v1, v2)";
        }
        if (opc.containsKey("abrir") && !(opc.get("abrir").equals("sim") || opc.get("abrir").equals("nao"))) {
            return "abrir= precisa ser sim ou nao";
        }
        int cx = cxI, cz = czI;
        Map<String, String> o = new HashMap<String, String>(opc);
        String ondeTxt = "mundo " + dim + ", chunk (" + cx + ", " + cz + ")";
        if (marcar) {
            o.put("valor", pos.get(2));
            FILA.add(new Pedido("marcar", dim, cx, cz, o));
            return "injetar marcar: pedido anotado para " + ondeTxt + ", valor " + pos.get(2) + "; no proximo tick a principal carrega o chunk (gera, se nao existir), poe um bau em ("
                    + InjecaoMarca.x(cx) + ", " + InjecaoMarca.Y + ", " + InjecaoMarca.z(cz) + ") com um papel chamado '" + InjecaoMarca.nome(cx, cz, pos.get(2)) + "' e marca o chunk como modificado."
                    + " Para ir ao disco: save-all (ou o descarregamento). Offline: tools/mundo_entidades.py mostra 'marcador <mundo> <nome> 1'.";
        }
        FILA.add(new Pedido(tipo, dim, cx, cz, o));
        if (tipo.equals("descarregar")) {
            return "injetar descarregar: pedido anotado para " + ondeTxt + "; no proximo tick a principal chama CPS.unloadChunksIfNotNearSpawn (so entra na fila fora da area do spawn); o chunk desce no tick do mundo (veja 'descarga do chunk' no log) e e SALVO ao descer.";
        }
        return "injetar ler: pedido anotado para " + ondeTxt + "; no proximo tick a principal diz se o chunk esta carregado (o dado vem da MEMORIA) ou so no disco (o dado vem do disco) e qual marcador ele tem. Nao gera terreno e nao marca o chunk.";
    }

    private static Integer inteiro(String s) {
        try {
            return Integer.valueOf(Integer.parseInt(s));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long numero(String s, long padrao) {
        if (s == null) {
            return padrao;
        }
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return padrao;
        }
    }
}
