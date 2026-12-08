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

import hoshiestar.config.HoshiestarConfig;
import hoshiestar.teste.Verifica;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Degrau C, passo 3: as recusas do boot (funcao pura {@link Recusas#avaliar}, com as listas revisadas injetadas pelo teste) e
 * o comando {@code hoshie porta} (so texto). {@code TesteRecusasPorta <pasta de trabalho>}.
 */
public final class TesteRecusasPorta {

    static int n;

    static ParametrosPorta params(File base, String yml) throws Exception {
        File f = new File(base, "r" + (n++) + ".yml");
        Files.write(f.toPath(), yml.getBytes(Charset.forName("UTF-8")));
        return ParametrosPorta.ler(HoshiestarConfig.carregar(f));
    }

    static Map<String, String> ver(String... kv) {
        Map<String, String> m = new HashMap<String, String>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TesteRecusasPorta");
        try {
            File base = new File(args[0]);
            base.mkdirs();
            Map<String, String> semVer = Collections.emptyMap();
            Map<String, Set<String>> semTerc = Collections.emptyMap();
            List<String> semInj = Collections.emptyList();
            Map<String, String> semAchado = Collections.emptyMap();

            // producao hoje: listas revisadas vazias
            v.sim(Revisados.VEREDITOS.isEmpty() && Revisados.TERCEIROS.isEmpty() && Revisados.INJECOES_EXIGIDAS.isEmpty(),
                    "as listas revisadas de producao nascem vazias (passo 5 as preenche)");

            ParametrosPorta contar = params(base, "porta:\n  ligado: true\n  modo: contar\n");
            ParametrosPorta principal = params(base, "porta:\n  ligado: true\n  modo: principal\n");
            ParametrosPorta corrigir = params(base, "porta:\n  ligado: true\n  modo: corrigir\n");
            ParametrosPorta soUm = params(base, "porta:\n  ligado: true\n  modo: contar\n  modo_por_mundo: 'smp:corrigir'\n");
            ParametrosPorta desligada = params(base, "porta:\n  ligado: false\n  modo: corrigir\n");

            Recusas.Resultado r = Recusas.avaliar(contar, semVer, semInj, semTerc, semAchado);
            v.sim(!r.modoForteRecusado() && r.motivosRaio.isEmpty(), "(recusa) modo contar: nada a recusar, mesmo com lista de vereditos vazia");
            r = Recusas.avaliar(principal, semVer, semInj, semTerc, semAchado);
            v.sim(r.modoForteRecusado() && r.motivosModoForte.get(0).contains("lista de vereditos vazia"), "(recusa) principal com vereditos vazios: recusa com motivo: " + r.motivosModoForte);
            r = Recusas.avaliar(corrigir, semVer, semInj, semTerc, semAchado);
            v.sim(r.modoForteRecusado(), "(recusa) corrigir com vereditos vazios: recusa");
            r = Recusas.avaliar(soUm, semVer, semInj, semTerc, semAchado);
            v.sim(r.modoForteRecusado(), "(recusa) modo forte so num mundo (modo_por_mundo): recusa");
            r = Recusas.avaliar(desligada, semVer, semInj, semTerc, semAchado);
            v.sim(!r.modoForteRecusado(), "(recusa) porta desligada: nao avalia nada");
            // vereditos presentes
            Map<String, String> v1 = ver("CPS.loadChunk", "ok", "CIP.callStage2", "ok");
            r = Recusas.avaliar(principal, v1, Arrays.asList("CPS.loadChunk", "CIP.callStage2"), semTerc, semAchado);
            v.sim(!r.modoForteRecusado(), "(recusa) todas as injecoes exigidas com veredito: permitido");
            r = Recusas.avaliar(principal, v1, Arrays.asList("CPS.loadChunk", "CW.loadChunk"), semTerc, semAchado);
            v.sim(r.modoForteRecusado() && r.motivosModoForte.get(0).contains("CW.loadChunk"), "(recusa) injecao sem veredito: recusa e diz qual: " + r.motivosModoForte);
            // jar de terceiros
            Map<String, Set<String>> terc = new HashMap<String, Set<String>>();
            terc.put("hodgepodge", new HashSet<String>(Arrays.asList("aaaa", "bbbb")));
            r = Recusas.avaliar(principal, v1, semInj, terc, ver("hodgepodge", "cccc"));
            v.sim(r.modoForteRecusado() && r.motivosModoForte.get(0).contains("SHA-256 diferente"), "(recusa) jar com SHA-256 diferente: recusa: " + r.motivosModoForte);
            r = Recusas.avaliar(principal, v1, semInj, terc, ver("hodgepodge", "bbbb"));
            v.sim(!r.modoForteRecusado(), "(recusa) jar com SHA-256 revisado: permitido");
            r = Recusas.avaliar(principal, v1, semInj, terc, semAchado);
            v.sim(!r.modoForteRecusado(), "(recusa) jar ausente: nao recusa");
            r = Recusas.avaliar(contar, v1, semInj, terc, ver("hodgepodge", "cccc"));
            v.sim(r.modoForteRecusado(), "(recusa) jar diferente recusa tambem com a porta em contar ligada (so conta: o motivo aparece)");
            r = Recusas.avaliar(desligada, v1, semInj, terc, ver("hodgepodge", "cccc"));
            v.sim(!r.modoForteRecusado(), "(recusa) jar diferente com a porta desligada: nada");

            // modo efetivo por mundo
            Recusas.Resultado rec = Recusas.avaliar(soUm, semVer, semInj, semTerc, semAchado);
            String[] e = Recusas.modoEfetivo(soUm, rec, 4, "smp");
            v.sim("contar".equals(e[0]) && e[1].contains("recusado"), "(efetivo) smp pediu corrigir e ficou em contar, com motivo: " + e[1]);
            e = Recusas.modoEfetivo(soUm, rec, 4, "outro");
            v.igual("contar", e[0], "(efetivo) outro mundo: contar");
            Recusas.Resultado ok = Recusas.avaliar(soUm, v1, semInj, semTerc, semAchado);
            v.igual("corrigir", Recusas.modoEfetivo(soUm, ok, 4, "smp")[0], "(efetivo) com veredito, smp corrige");
            e = Recusas.modoEfetivo(desligada, Recusas.avaliar(desligada, semVer, semInj, semTerc, semAchado), 0, null);
            v.igual("desligado", e[0], "(efetivo) porta desligada");
            ParametrosPorta so = params(base, "porta:\n  ligado: true\n  mundos: 'survival,7'\n");
            Recusas.Resultado rso = Recusas.avaliar(so, semVer, semInj, semTerc, semAchado);
            v.igual("contar", Recusas.modoEfetivo(so, rso, 1, "Survival")[0], "(efetivo) mundo listado em porta.mundos");
            v.igual("fora", Recusas.modoEfetivo(so, rso, 1, "outro")[0], "(efetivo) mundo fora de porta.mundos");
            v.igual("contar", Recusas.modoEfetivo(so, rso, 7, null)[0], "(efetivo) mundo listado por numero");

            // Java 21 (passo 4): a porta ligada recusa ligar quando o pacote 65 esta indisponivel (motivo legivel, nao e "contar")
            String semJ21 = "j21.ligado: false (interruptor do Java 21 desligado; nenhuma classe 65 e carregada)";
            v.sim(rso.motivoNaoLiga == null, "(j21) sem o motivo, a porta pode ligar");
            Recusas.Resultado rj = rso.comNaoLiga(semJ21);
            e = Recusas.modoEfetivo(so, rj, 1, "Survival");
            v.sim("desligado".equals(e[0]) && e[1].contains("porta recusa ligar") && e[1].contains("j21.ligado: false"), "(j21) modo efetivo: desligado, com o motivo: " + e[1]);
            v.igual("desligado", Recusas.modoEfetivo(so, rj, 7, null)[0], "(j21) vale para todo mundo da porta");
            e = Recusas.modoEfetivo(desligada, Recusas.avaliar(desligada, semVer, semInj, semTerc, semAchado).comNaoLiga(semJ21), 0, null);
            v.igual("porta.ligado: false", e[1], "(j21) porta desligada no config: o motivo e o do config, nao o do Java 21");
            v.sim(!rj.modoForteRecusado() && rj.motivosModoForte.isEmpty(), "(j21) nao e recusa de modo forte (os mundos nao ficam em contar: a porta nao liga)");
            String tj = String.join("\n", ComandoPorta.executar(new String[0], new int[] {1}, new String[] {"survival"}, so, rj, so.raios));
            v.sim(tj.contains("porta recusa ligar (Java 21): " + semJ21) && tj.contains("j21.ligado: false") && !tj.contains("recusas do boot: nenhuma"),
                    "(j21) hoshie porta estado mostra o motivo: " + tj);

            // raio < 1 e nome inexistente
            ParametrosPorta raio = params(base, "porta:\n  ligado: true\nregioes:\n  raio_por_mundo: 'a:0,b:2,naoexiste:3'\n");
            Recusas.Resultado rr = Recusas.avaliar(raio, semVer, semInj, semTerc, semAchado);
            v.igual(1, rr.motivosRaio.size(), "(raio) raio 0: uma recusa com motivo");
            v.sim(rr.motivosRaio.get(0).contains("menor que 1"), "(raio) motivo: " + rr.motivosRaio.get(0));
            v.sim(!rr.modoForteRecusado(), "(raio) raio recusado nao recusa a porta");
            v.igual(2, raio.raios.naoResolvidos().size(), "(raio) 'b' e 'naoexiste' ainda sem mundo: so aviso (o 'a' foi recusado, nao conta)");
            v.sim(rr.motivosRaio.size() == 1, "(raio) nome inexistente nao entra nas recusas");

            // comando
            Recusas.Resultado rcmd = Recusas.avaliar(principal, semVer, semInj, semTerc, semAchado);
            String[] est = ComandoPorta.executar(new String[0], new int[] {0, 7}, new String[] {"world", "survival"}, principal, rcmd, principal.raios);
            String t = String.join("\n", est);
            v.sim(t.contains("mundo 0 (world): porta contar [pedido principal recusado") && t.contains("mundo 7 (survival)"), "(comando) estado: modo efetivo por mundo e motivo");
            v.sim(t.contains("recusas do boot") && t.contains("lista de vereditos vazia"), "(comando) estado lista os motivos de recusa");
            v.sim(t.contains("raio de juncao 3"), "(comando) estado mostra o raio por mundo");
            String t2 = String.join("\n", ComandoPorta.executar(new String[] {"estado"}, new int[] {0}, new String[] {"x"}, raio, rr, raio.raios));
            v.sim(t2.contains("RECUSADO") && t2.contains("menor que 1") && t2.contains("nome ainda sem mundo"), "(comando) estado mostra recusa do raio e nome sem mundo: " + t2);
            v.sim(String.join("\n", ComandoPorta.executar(new String[] {"pilhas"}, null, null, principal, rcmd, null)).contains("sem porta ativa"), "(comando) pilhas: sem porta ativa");
            v.sim(String.join("\n", ComandoPorta.executar(new String[] {"quem", "0", "0"}, null, null, principal, rcmd, null)).contains("sem porta ativa"), "(comando) quem: sem porta ativa");
            v.sim(String.join("\n", ComandoPorta.executar(new String[] {"modo", "contar"}, null, null, principal, rcmd, null)).contains("passo 6"), "(comando) modo: passo 6");
            v.sim(String.join("\n", ComandoPorta.executar(new String[] {"lixo"}, null, null, principal, rcmd, null)).startsWith("uso:"), "(comando) subcomando desconhecido: uso");
            v.sim(ComandoPorta.executar(new String[0], null, null, null, null, null)[0].contains("ainda nao lidas"), "(comando) sem chaves lidas: avisa");
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }
}
