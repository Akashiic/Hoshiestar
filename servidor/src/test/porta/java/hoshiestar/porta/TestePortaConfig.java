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

/**
 * Degrau C, passo 3: as chaves porta.*, leitura.*, gravacao.* e regioes.raio_por_mundo do hoshiestar.yml: padroes (com
 * {@code porta.trava_nao_entrega = true}, decisao 59d), leitura de um arquivo valido, valores invalidos e a conferencia das
 * faixas em {@link ParametrosPorta}. {@code TestePortaConfig <pasta de trabalho>}.
 */
public final class TestePortaConfig {

    static final Charset UTF8 = Charset.forName("UTF-8");

    public static void main(String[] args) throws Exception {
        Verifica v = new Verifica("TestePortaConfig");
        try {
            File base = new File(args[0]);
            base.mkdirs();
            padroes(v, new File(base, "padrao.yml"));
            valido(v, new File(base, "valido.yml"));
            invalido(v, new File(base, "invalido.yml"));
        } catch (Throwable t) {
            v.erro("excecao no teste", t);
        }
        v.fim();
    }

    static void padroes(Verifica v, File f) throws Exception {
        f.delete();
        HoshiestarConfig c = HoshiestarConfig.carregar(f);
        v.sim(c.avisos().isEmpty(), "(padroes) arquivo novo sem avisos: " + c.avisos());
        v.sim(!c.porta_ligado && !c.leitura_ligado && !c.gravacao_ligado, "(padroes) tres interruptores desligados");
        v.sim(!c.j21_ligado, "(padroes) j21.ligado desligado");
        v.igual("contar", c.porta_modo, "(padroes) porta.modo");
        v.igual("", c.porta_mundos, "(padroes) porta.mundos");
        v.igual("", c.porta_modoPorMundo, "(padroes) porta.modo_por_mundo");
        v.igual(1000, c.porta_avisoEsperaMs, "(padroes) porta.aviso_espera_ms");
        v.igual(5000, c.porta_prazoMs, "(padroes) porta.prazo_ms");
        v.igual(60, c.porta_recuoS, "(padroes) porta.recuo_s");
        v.sim(c.porta_travaNaoEntrega, "(padroes) porta.trava_nao_entrega = TRUE (decisao 59d, A10 aceita)");
        v.igual("erro", c.porta_aninhadoGeracao, "(padroes) porta.aninhado_geracao");
        v.igual("devolver", c.porta_aninhadoEtapa2, "(padroes) porta.aninhado_etapa2");
        v.igual("", c.leitura_mundos, "(padroes) leitura.mundos");
        v.igual("quarentena", c.leitura_aoFalhar, "(padroes) leitura.ao_falhar");
        v.igual("", c.gravacao_mundos, "(padroes) gravacao.mundos");
        v.igual(4096, c.gravacao_maxFalhou, "(padroes) gravacao.max_falhou");
        v.igual(30, c.gravacao_prazoFinalS, "(padroes) gravacao.prazo_final_s");
        v.igual("", c.regioes_raioPorMundo, "(padroes) regioes.raio_por_mundo");
        String txt = new String(Files.readAllBytes(f.toPath()), UTF8);
        for (String k : new String[] {"trava_nao_entrega: true", "raio_por_mundo", "modo_por_mundo", "prazo_final_s", "ao_falhar: quarentena"}) {
            v.sim(txt.contains(k), "(padroes) o arquivo criado traz '" + k + "'");
        }
        ParametrosPorta p = ParametrosPorta.ler(c);
        v.sim(p.avisos.isEmpty(), "(padroes) ParametrosPorta sem avisos: " + p.avisos);
        v.sim(!p.pedeModoForte(), "(padroes) nenhum modo forte pedido");
        v.sim(p.raios.vazio() && p.raios.recusas().isEmpty(), "(padroes) raios vazios");
        // arquivo completo e valido nao e regravado
        long antes = f.lastModified();
        HoshiestarConfig c2 = HoshiestarConfig.carregar(f);
        v.sim(c2.avisos().isEmpty() && f.lastModified() == antes, "(padroes) segunda leitura: sem avisos e sem regravar");
    }

    static void valido(Verifica v, File f) throws Exception {
        String yml = "porta:\n  ligado: true\n  modo: principal\n  mundos: 'survival,smp,7'\n  modo_por_mundo: 'skyblock:contar,smp:corrigir'\n"
                + "  aviso_espera_ms: 250\n  prazo_ms: 7000\n  recuo_s: 10\n  trava_nao_entrega: false\n  aninhado_geracao: contar\n  aninhado_etapa2: erro\n"
                + "leitura:\n  ligado: true\n  mundos: 'survival'\n  ao_falhar: parar\n"
                + "gravacao:\n  ligado: true\n  mundos: '0,1'\n  max_falhou: 100\n  prazo_final_s: 5\n"
                + "j21:\n  ligado: true\n"
                + "regioes:\n  raio_por_mundo: 'survival:3,smp:2,skyblock:mundo,9:1'\n";
        Files.write(f.toPath(), yml.getBytes(UTF8));
        HoshiestarConfig c = HoshiestarConfig.carregar(f);
        // faltam as outras chaves do arquivo: so confere os valores lidos (avisos de "falta" nao existem: item faltando usa padrao)
        v.sim(c.porta_ligado && c.leitura_ligado && c.gravacao_ligado, "(valido) tres interruptores ligados");
        v.sim(c.j21_ligado, "(valido) j21.ligado lido (secao j21, chave ligado)");
        v.igual("principal", c.porta_modo, "(valido) porta.modo");
        v.igual("survival,smp,7", c.porta_mundos, "(valido) porta.mundos");
        v.igual(250, c.porta_avisoEsperaMs, "(valido) aviso_espera_ms");
        v.sim(!c.porta_travaNaoEntrega, "(valido) trava_nao_entrega false lido");
        v.igual("parar", c.leitura_aoFalhar, "(valido) leitura.ao_falhar");
        v.igual(100, c.gravacao_maxFalhou, "(valido) max_falhou");
        v.igual("survival:3,smp:2,skyblock:mundo,9:1", c.regioes_raioPorMundo, "(valido) regioes.raio_por_mundo");
        ParametrosPorta p = ParametrosPorta.ler(c);
        v.sim(p.avisos.isEmpty(), "(valido) ParametrosPorta sem avisos: " + p.avisos);
        v.sim(p.pedeModoForte(), "(valido) modo forte pedido");
        v.igual("contar", p.modoPedido(5, "skyblock"), "(valido) skyblock: contar (modo_por_mundo)");
        v.igual("corrigir", p.modoPedido(5, "SMP"), "(valido) smp: corrigir");
        v.igual("principal", p.modoPedido(5, "survival"), "(valido) survival: o modo padrao");
        v.sim(ParametrosPorta.vale(p.mundos, 7, null) && ParametrosPorta.vale(p.mundos, 5, "Survival") && !ParametrosPorta.vale(p.mundos, 5, "skyblock"),
                "(valido) porta.mundos: 7 e survival valem, skyblock nao");
        v.sim(ParametrosPorta.vale(p.gravacaoMundos, 1, null) && !ParametrosPorta.vale(p.gravacaoMundos, 2, "x"), "(valido) gravacao.mundos por numero");
        v.igual(1, p.raios.raioDaDim(9), "(valido) raio da dimensao 9 = 1");
        v.sim(p.raios.recusas().isEmpty(), "(valido) sem recusa de raio");
    }

    static void invalido(Verifica v, File f) throws Exception {
        String yml = "porta:\n  ligado: true\n  modo: talvez\n  modo_por_mundo: 'a:xis,b:corrigir'\n  prazo_ms: 0\n  aviso_espera_ms: 3600001\n"
                + "  aninhado_geracao: nunca\n  mundos: ':3'\nleitura:\n  ao_falhar: apagar\ngravacao:\n  max_falhou: -5\n  prazo_final_s: 99999\n"
                + "regioes:\n  raio_por_mundo: 'a:0,b:-1,c:abc,d:2'\n";
        Files.write(f.toPath(), yml.getBytes(UTF8));
        HoshiestarConfig c = HoshiestarConfig.carregar(f);
        ParametrosPorta p = ParametrosPorta.ler(c);
        v.igual("contar", p.modo, "(invalido) modo invalido: usa contar");
        v.igual(5000, p.prazoMs, "(invalido) prazo_ms = 0 fora da faixa: 5000");
        v.igual(1000, p.avisoEsperaMs, "(invalido) aviso_espera_ms fora da faixa: 1000");
        v.igual("erro", p.aninhadoGeracao, "(invalido) aninhado_geracao invalido: erro");
        v.igual("quarentena", p.leituraAoFalhar, "(invalido) leitura.ao_falhar invalido: quarentena");
        v.igual(4096, p.maxFalhou, "(invalido) max_falhou negativo: 4096");
        v.igual(30, p.prazoFinalS, "(invalido) prazo_final_s fora da faixa: 30");
        v.igual("contar", p.modoPedido(1, "a"), "(invalido) modo_por_mundo 'a:xis': usa o padrao");
        v.igual("corrigir", p.modoPedido(1, "b"), "(invalido) 'b:corrigir' vale");
        v.sim(p.mundos.vazia(), "(invalido) porta.mundos ':3' sem mundo: lista vazia");
        String tudo = p.avisos.toString();
        for (String k : new String[] {"porta.modo", "porta.prazo_ms", "porta.aviso_espera_ms", "porta.aninhado_geracao", "leitura.ao_falhar",
            "gravacao.max_falhou", "gravacao.prazo_final_s", "porta.modo_por_mundo", "porta.mundos"}) {
            v.sim(tudo.contains(k), "(invalido) aviso para " + k);
        }
        v.igual(3, p.raios.recusas().size(), "(invalido) raio_por_mundo: tres recusas (0, -1, abc); d:2 vale");
        v.igual(3, p.raios.raioDaDim(5), "(invalido) dimensao sem item: 3");
    }
}
