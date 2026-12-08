#!/usr/bin/env python3
# Hoshiestar - mutacoes do nucleo da porta (Degrau C, passo 4, parte B): a prova dos testes j21.
#
# Uso:
#   python3 <workspace>/src/test/j21/mutacoes-porta.py <workspace> [--so-bateria|--so-nucleo|--ensaio] [nome...]
#   (--ensaio: so aplica e compila cada defeito, para conferir a tabela depois de mexer no nucleo)
#
# Para cada defeito da tabela M (ou so para os nomes dados), copia as fontes de src/main/java21 para uma pasta de
# trabalho, aplica UM defeito (uma ou mais trocas de texto num so conceito), compila com o javac 21 (--release 21,
# -Xlint:all -Werror, como o build) e roda, contra as classes defeituosas:
#   1. TesteNucleoPorta (os testes de cenario do passo 4, com os da rodada 2 em TesteRevisao) e
#   2. BateriaPorta --mutacao (a bateria de estresse na dose curta; o vigia dela derruba a JVM se travar).
# Os testes (classes de src/test/j21/java) sao compilados UMA vez contra o nucleo original: so usam a API publica, que
# nenhuma mutacao muda. O defeito e PEGO se algum dos dois falha (saida != 0, linha "FALHOU" ou "TRAVOU").
# "SOBREVIVEU" quer dizer que falta teste. A tabela mostra qual teste pegou e a primeira linha de falha.
# Antes das mutacoes roda o CONTROLE (nucleo sem defeito): se ele falhar, o script para.
# Nada no workspace e alterado. Leva alguns minutos por defeito (os que travam esperam o vigia). Nao roda dentro do
# servidor/test.sh (e lento); rode quando mexer no nucleo ou nos testes dele. Saida 0 = todos pegos.
#
# Variaveis: JAVA8_HOME (javac que compila a fachada ponte21, bytecode 52), JAVA21_HOME, HOSHIE_SAIDA (pasta de trabalho;
# padrao: uma pasta temporaria nova), HOSHIE_TEMPO_BATERIA (segundos, padrao 420).
import glob
import os
import shutil
import subprocess
import sys
import tempfile

P = 'src/main/java21/hoshiestar/j21/porta/'
PEDIDO = 'Pedido.java'
MUNDO = 'PortaMundo.java'
PORTAS = 'Portas.java'
PILHA = 'PilhaThread.java'

# nome -> (lista de (arquivo, trecho original, trecho mutado), o que o defeito e, invariante do contrato)
M = {
    # ---- I6 posse atomica do pedido
    'posse_pegar_nao_atomica': ([(PEDIDO, "return estado.compareAndSet(NA_FILA, EM_EXECUCAO);",
                                  "if (estado.get() == NA_FILA) { java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L); estado.set(EM_EXECUCAO); return true; } return false;")],
                                 'a principal pega o pedido sem troca atomica (testa e depois escreve)', 'I6 posse atomica'),
    'posse_desistir_nao_atomica': ([(PEDIDO, "if (estado.compareAndSet(NA_FILA, motivo)) {\n            fim.countDown();",
                                     "if (estado.get() == NA_FILA) {\n            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);\n            estado.set(motivo);\n            fim.countDown();")],
                                    'a thread de fora desiste (prazo, parada, cancelamento) sem troca atomica', 'I6 posse atomica'),
    'dreno_ignora_posse': ([(MUNDO, "            if (!p.pegar()) {\n                continue;\n            }\n", "            p.pegar();\n")],
                           'o dreno executa o pedido mesmo quando perdeu a troca (a thread ja desistiu ou foi cancelada)', 'I6 posse atomica'),
    # ---- I7 prazo so antes do comeco
    'prazo_vale_depois_do_comeco': ([(MUNDO, "if (st == Pedido.NA_FILA && agora - t0 >= prazo) {", "if (agora - t0 >= prazo) {"),
                                     (PEDIDO, "if (estado.compareAndSet(NA_FILA, motivo)) {", "if (estado.compareAndSet(NA_FILA, motivo) || (motivo == DESISTIU_PRAZO && estado.compareAndSet(EM_EXECUCAO, motivo))) {")],
                                    'o prazo vale tambem com o pedido EM_EXECUCAO: a thread desiste e carrega, e a principal carrega de novo (carga dupla)', 'I7 prazo so antes do comeco'),
    # ---- I8 toda volta passa pela guarda do B
    'guarda_pulada_na_volta': ([(MUNDO, "        guarda.passar();\n        Bilhete b;\n        try {\n            b = executarAqui(x, z, sincrona, pt, motivo);",
                                 "        Bilhete b;\n        try {\n            b = executarAqui(x, z, sincrona, pt, motivo);")],
                               'a volta (prazo, parada, rebaixamento, A10) carrega sem passar pela guarda do B', 'I8 toda volta passa pela guarda'),
    'guarda_pulada_so_no_prazo': ([(MUNDO, "        guarda.passar();\n        Bilhete b;\n        try {\n            b = executarAqui(x, z, sincrona, pt, motivo);",
                                    "        if (motivo != Executa.VOLTA_PRAZO) {\n            guarda.passar();\n        }\n        Bilhete b;\n        try {\n            b = executarAqui(x, z, sincrona, pt, motivo);")],
                                  'so a volta do prazo pula a guarda (a fase do B aberta, a thread de fora carrega)', 'I8 toda volta passa pela guarda'),
    # ---- I1 sem trava nossa ao chamar o jogo
    'trava_segurada_no_dreno': ([(MUNDO, "                r = carga.carregar(p.x, p.z);", "                synchronized (this) {\n                    r = carga.carregar(p.x, p.z);\n                }")],
                                'o dreno segura o monitor do mundo enquanto chama o jogo', 'I1 sem trava nossa'),
    'trava_segurada_na_guarda': ([(MUNDO, "        guarda.passar();\n        Bilhete b;\n        try {\n            b = executarAqui(x, z, sincrona, pt, motivo);",
                                   "        synchronized (this) {\n            guarda.passar();\n        }\n        Bilhete b;\n        try {\n            b = executarAqui(x, z, sincrona, pt, motivo);")],
                                 'a volta segura o monitor do mundo ao chamar a guarda do B (que pode bloquear no portao)', 'I1 sem trava nossa'),
    'lock_segurado_no_dreno': ([(MUNDO, "    private static final Bilhete ENTREGAR = Bilhete.cancelado();",
                                 "    private static final java.util.concurrent.locks.ReentrantLock TRAVA_MUT = new java.util.concurrent.locks.ReentrantLock();\n    private static final Bilhete ENTREGAR = Bilhete.cancelado();"),
                                (MUNDO, "                r = carga.carregar(p.x, p.z);",
                                 "                TRAVA_MUT.lock();\n                try {\n                    r = carga.carregar(p.x, p.z);\n                } finally {\n                    TRAVA_MUT.unlock();\n                }")],
                               'o dreno segura um ReentrantLock (sincronizador, nao monitor) enquanto chama o jogo', 'I1 sem trava nossa (sincronizador)'),
    'espera_dentro_de_monitor': ([(MUNDO, "                p.esperar(Math.max(ate, 1L));", "                synchronized (this) {\n                    p.esperar(Math.max(ate, 1L));\n                }")],
                                 'a thread de fora espera a principal segurando o monitor do mundo (as outras threads ficam BLOCKED no nosso codigo)', 'I1 sem trava nossa'),
    # ---- I3 remocao condicional / finally
    'saida_nao_remove': ([(MUNDO, "                reg.remove(e.chave, e);\n            }\n        } catch (RuntimeException ex) {\n            erroNosso(ex, \"saida", "                // defeito: esquecer de tirar a entrada no finally\n            }\n        } catch (RuntimeException ex) {\n            erroNosso(ex, \"saida")],
                         'o finally do involucro nao tira a entrada do registro (a orfa de excecao fica e o proximo pedido vira "aninhado")', 'I3 remocao no finally'),
    'saida_remove_por_chave': ([(MUNDO, "                reg.remove(e.chave, e);\n            }\n        } catch (RuntimeException ex) {\n            erroNosso(ex, \"saida", "                reg.remove(e.chave);\n            }\n        } catch (RuntimeException ex) {\n            erroNosso(ex, \"saida")],
                               'o finally tira a entrada por chave, sem conferir se ainda e a dele', 'I3 remocao condicional'),
    # ---- I5 aninhado
    'cruzado_visto_como_aninhado': ([(MUNDO, "        Entrada e = reg.get(chave(x, z));\n        boolean orfa = false;\n        if (e != null && e.dono == eu) {", "        Entrada e = reg.get(chave(x, z));\n        boolean orfa = false;\n        if (e != null) {")],
                                    'o dono da entrada nao e conferido: carga de outra thread em transito e contada como aninhado', 'I5 aninhado so da propria thread'),
    'aninhado_geracao_sem_erro': ([(MUNDO, "        if (p.aninhadoGeracaoErro()) {", "        if (false) {")],
                                  'o aninhado verdadeiro na geracao nao lanca o Error (segue como hoje)', 'I5 aninhado detectado (geracao)'),
    'aninhado_etapa2_nao_devolve': ([(MUNDO, "                cont.somar(Contador.DEVOLVIDO_EM_CONSTRUCAO);\n                return Bilhete.devolver(o);", "                cont.somar(Contador.DEVOLVIDO_EM_CONSTRUCAO);\n                return seguirAninhado(e, ptDoInvolucro);")],
                                    'o aninhado verdadeiro na etapa 2 nao devolve o objeto em construcao (a etapa 2 roda de novo)', 'I5 aninhado detectado (etapa 2)'),
    'aninhado_nao_contado': ([(MUNDO, "        cont.somar(Contador.ANINHADO);\n        amostras.registrar(Amostras.Tipo.ANINHADO, x, z);", "        amostras.registrar(Amostras.Tipo.ANINHADO, x, z);")],
                             'o aninhado verdadeiro nao entra no contador', 'contagem do aninhado'),
    'orfa_sem_finally_nao_trocada': ([(MUNDO, "} else if (!e.comFinally && pt.semCarga()) {", "} else if (false) {")],
                                     'a orfa "sem finally" (originalLoadChunk) nao e reconhecida: o pedido novo vira aninhado', 'I5 orfa sem finally trocada'),
    # ---- I9 nenhuma thread espera a carga de outra / a principal nunca espera
    'principal_entrega_e_espera': ([(PORTAS, "        if (quem.principal()) {\n            return Executa.PRINCIPAL;\n        }\n", "")],
                                   'a principal e tratada como thread de fora: entrega ao dreno e espera por ele mesma', 'I9 a principal nunca espera'),
    'cruzado_espera_a_outra': ([(MUNDO, "        cruzado(x, z);\n        Thread eu = Thread.currentThread();\n        Entrada marca",
                                 "        cruzado(x, z);\n        for (long t0 = System.nanoTime(); reg.get(k) != null && reg.get(k).dono != Thread.currentThread() && System.nanoTime() - t0 < 5_000_000_000L; ) {\n            Thread.onSpinWait();\n        }\n        Thread eu = Thread.currentThread();\n        Entrada marca")],
                               'o cruzado espera a carga da outra thread terminar (ate 5 s)', 'I9 nenhuma thread espera a carga de outra'),
    # ---- excecoes (a), (b), (c)
    'excecao_es_removida': ([(PORTAS, "        if (quem.threadDeES()) {\n            return Executa.ES;\n        }\n", "")],
                            'a thread de E/S de chunks deixa de ser excecao (a): entrega e espera a principal', 'regra (a)'),
    'excecao_gerenciador_removida': ([(PORTAS, "        if (quem.seguraGerenciador()) {\n            return Executa.GERENCIADOR;\n        }\n", "")],
                                     'quem segura o monitor do gerenciador deixa de ser excecao (b): entrega e espera a principal', 'regra (b)'),
    'excecao_parada_removida': ([(PORTAS, "        if (parada) {\n            return Executa.PARADA;\n        }\n", "")],
                                'depois da bandeira de parada o pedido novo continua entregando e esperando', 'regra (c)'),
    # ---- A10, recuo
    'a10_ignorada': ([(PORTAS, "if (m.parametros().travaNaoEntrega() && trava.seguraMonitor()) {", "if (false) {")],
                     'a thread com monitor entrega e espera a principal (a principal pode precisar do monitor: deadlock)', 'A10 thread com monitor nao entrega'),
    'recuo_ignorado': ([(PORTAS, "        if (pt.emRecuo) {", "        if (false) {")],
                       'depois de pagar o prazo a thread volta a entregar e esperar (sem recuo)', 'recuo'),
    # ---- parada, rebaixamento, cancelamento
    'parada_nao_acorda_a_fila': ([(PORTAS, "            m.acordarFila(Pedido.DESISTIU_PARADA, Contador.ACORDADOS_PARADA);\n", "")],
                                 'a bandeira de parada nao acorda os pedidos NA_FILA (a thread espera o prazo)', 'parada acorda so os da fila'),
    'parada_acorda_o_em_execucao': ([(PEDIDO, "if (estado.compareAndSet(NA_FILA, motivo)) {", "if (estado.compareAndSet(NA_FILA, motivo) || (motivo == DESISTIU_PARADA && estado.compareAndSet(EM_EXECUCAO, motivo))) {")],
                                    'a parada tambem acorda o pedido EM_EXECUCAO (a thread carrega, a principal carrega: carga dupla)', 'parada acorda so os da fila'),
    'rebaixa_acorda_o_em_execucao': ([(PEDIDO, "if (estado.compareAndSet(NA_FILA, motivo)) {", "if (estado.compareAndSet(NA_FILA, motivo) || (motivo == DESISTIU_REBAIXOU && estado.compareAndSet(EM_EXECUCAO, motivo))) {")],
                                    'o rebaixamento (na releitura da thread) tambem acorda o pedido EM_EXECUCAO (carga dupla)', 'rebaixamento acorda so os da fila'),
    'parada_bandeira_depois_da_varredura': ([(PORTAS, "        parada = true;\n        for (PortaMundo m : mundos) {\n            m.acordarFila(Pedido.DESISTIU_PARADA, Contador.ACORDADOS_PARADA);\n        }",
                                              "        for (PortaMundo m : mundos) {\n            m.acordarFila(Pedido.DESISTIU_PARADA, Contador.ACORDADOS_PARADA);\n        }\n        parada = true;")],
                                            'a bandeira e escrita depois de varrer a fila (pedido que entra no meio nao e visto)', 'parada: ordem bandeira/varredura'),
    'releitura_depois_do_offer_removida': ([(MUNDO, "        if (portas.paradaEmCurso()) {\n            if (p.tirarDaFila(Pedido.DESISTIU_PARADA)) {\n                cont.somar(Contador.ACORDADOS_PARADA);\n            }\n        } else if (modo.get() == Modo.CONTAR) {\n            if (p.tirarDaFila(Pedido.DESISTIU_REBAIXOU)) {\n                cont.somar(Contador.ACORDADOS_REBAIXAMENTO);\n            }\n        }\n", "")],
                                           'a thread nao relê a bandeira e o modo depois do offer (a janela entre a decisao e a fila fica aberta)', 'parada/rebaixamento sem janela'),
    'rebaixamento_nao_acorda_a_fila': ([(MUNDO, "            acordarFila(Pedido.DESISTIU_REBAIXOU, Contador.ACORDADOS_REBAIXAMENTO);\n", "")],
                                       'rebaixar para contar nao acorda os pedidos NA_FILA', 'rebaixamento acorda so os da fila'),
    'rebaixamento_acorda_ao_descer_um_degrau': ([(MUNDO, "        if (novo == Modo.CONTAR) {\n            acordarFila(", "        if (novo != Modo.CORRIGIR) {\n            acordarFila(")],
                                                'rebaixar corrigir->principal ja acorda a fila (so contar deve acordar)', 'rebaixamento acorda so quando vai a contar'),
    'modo_pode_subir': ([('Modo.java', "return novo.ordinal() <= ordinal();", "return true;")],
                        'o modo pode subir em execucao (contar -> principal): o rebaixamento deixa de ser so para baixo', 'I10 o modo so desce'),
    'cancelar_nao_cancela': ([(MUNDO, "if (!p.sincrona && p.x == x && p.z == z && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {", "if (false) {")],
                             'cancelar nao cancela nada (o pedido na fila e carregado mesmo assim)', 'cancelamento antes do comeco'),
    'cancelar_acorda_errado': ([(MUNDO, "if (!p.sincrona && p.x == x && p.z == z && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {", "if (!p.sincrona && p.x == x && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {")],
                               'cancelar ignora o z: cancela os pedidos de toda a coluna x', 'cancelamento so da coordenada'),
    'espera_nao_acordada_no_cancelamento': ([(PEDIDO, "estado.compareAndSet(NA_FILA, motivo)) {\n            fim.countDown();", "estado.compareAndSet(NA_FILA, motivo)) {\n            if (motivo == CANCELADO) {\n                return true;\n            }\n            fim.countDown();")],
                                            'o cancelamento muda o estado mas nao acorda quem espera', 'cancelamento acorda quem espera'),
    # ---- I11 erro nosso
    'erro_nosso_nao_rebaixa': ([(MUNDO, "                rebaixar(Modo.CONTAR, ERROS_PARA_REBAIXAR + \" erros do nosso codigo em 1 minuto\");", "")],
                               'tres erros do nosso codigo em 1 minuto nao rebaixam o mundo', 'I11 3 erros rebaixam'),
    'dreno_nao_apanha_error': ([(MUNDO, "            } catch (Throwable t) {\n                erro = t;\n                cont.somar(Contador.ERRO_NA_CARGA_DRENADA);", "            } catch (RuntimeException t) {\n                erro = t;\n                cont.somar(Contador.ERRO_NA_CARGA_DRENADA);")],
                               'o dreno so apanha RuntimeException: um Error da carga (ErroAninhado) mata a principal e deixa quem pediu esperando', 'dreno conclui sempre'),
    # ---- rodada 2 (achados da revisao de concorrencia; x1..x16 sao as mutacoes do revisor que sobreviveram na rodada 1)
    'dreno_sem_fim': ([(MUNDO, "        for (int i = 0; i < limite; i++) {\n            Pedido p = fila.poll();", "        for (;;) {\n            Pedido p = fila.poll();")],
                      'o dreno esvazia a fila inclusive o que chega durante (threads em laco prendem a principal no dreno)', 'dreno tem fim'),
    'orfa_entrega_e_espera': ([(MUNDO, "        if (orfa && (quem == null || quem == Executa.TRAVA)) {", "        if (false) {")],
                              'a orfa provavel (pode ser aninhado verdadeiro com a pilha vazia) entrega e espera a principal', 'I5 aninhado nunca espera'),
    'cruzado_contado_duas_vezes': ([(MUNDO, "        if (!pt.temMarcaCruzado(this, k)) {", "        if (true) {")],
                                   'o comeco do corpo conta de novo o cruzado que o involucro do mesmo pedido ja contou', 'CRUZADO um por pedido'),
    'marca_cruzado_vista_como_aninhado': ([(PILHA, "            if (itens[i].marcaAninhado && itens[i].chave == chave", "            if (itens[i].marca() && itens[i].chave == chave")],
                                          'a marca de cruzado casa com a de aninhado: um aninhado verdadeiro no corrigir passa sem a acao', 'I5 aninhado detectado com marca de cruzado'),
    'entregue_nao_conta_com_erro': ([(MUNDO, "                cont.somar(Executa.ENTREGUE); // um por carga entregue que a principal executou, inclusive a que lancou\n                Throwable erro = p.erro();\n                if (erro != null) {\n                    throw PortaMundo.<RuntimeException>relancar(erro);\n                }\n",
                                      "                Throwable erro = p.erro();\n                if (erro != null) {\n                    throw PortaMundo.<RuntimeException>relancar(erro);\n                }\n                cont.somar(Executa.ENTREGUE);\n")],
                                    'Executa.ENTREGUE nao conta a carga drenada que lancou', 'contador ENTREGUE um por carga'),
    'objeto_montado_null_nao_limpa': ([(MUNDO, "            if (e != null && e.dono == Thread.currentThread() && e.estado == Estado.CARREGANDO) {\n                e.objetoPermiteErro = false;",
                                        "            if (e != null && e.dono == Thread.currentThread() && e.estado == Estado.CARREGANDO && objeto != null) {\n                e.objetoPermiteErro = false;")],
                                      'objetoMontado(x, z, null) nao limpa o objeto (aninhado na geracao recebe o objeto descartado)', 'contrato do objeto montado'),
    'x1_rebaixa_modo_depois_da_varredura': ([
        (MUNDO, "    public boolean rebaixar(Modo novo, String motivo) {\n        for (;;) {",
                "    public boolean rebaixar(Modo novo, String motivo) {\n        if (novo == Modo.CONTAR && modo.get() != Modo.CONTAR) {\n            acordarFila(Pedido.DESISTIU_REBAIXOU, Contador.ACORDADOS_REBAIXAMENTO);\n        }\n        for (;;) {"),
        (MUNDO, "        if (novo == Modo.CONTAR) {\n            acordarFila(Pedido.DESISTIU_REBAIXOU, Contador.ACORDADOS_REBAIXAMENTO);\n        }\n        return true;", "        return true;")],
        'rebaixar varre a fila ANTES de escrever o modo (pedido que entra no meio nao e visto)', 'rebaixamento: ordem modo/varredura'),
    'x2_interrupcao_desiste_sem_troca': ([(MUNDO, "                interrompido = true; // a carga de hoje nao e interrompivel: guarda a marca e segue esperando",
                                           "                st = Pedido.DESISTIU_PRAZO; eu.interrupt(); break;")],
                                         'thread interrompida na espera desiste sem troca atomica (carga dupla se a principal pegou)', 'I6/I7 sob interrupcao'),
    'x7_parada_so_primeiro_mundo': ([(PORTAS, "        for (PortaMundo m : mundos) {\n            m.acordarFila(Pedido.DESISTIU_PARADA", "        for (PortaMundo m : mundos.subList(0, Math.min(1, mundos.size()))) {\n            m.acordarFila(Pedido.DESISTIU_PARADA")],
                                    'a parada so acorda a fila do primeiro mundo', 'parada acorda todos os mundos'),
    'x8_trava_segurada_no_diario': ([(MUNDO, "            portas.diario().aviso(texto, erro);", "            synchronized (this) {\n                portas.diario().aviso(texto, erro);\n            }")],
                                    'a porta segura o monitor do mundo ao chamar o Diario (log)', 'I1 sem trava nossa (diario)'),
    'x10_erros_fora_da_janela_rebaixam': ([(MUNDO, "            if (agora - maisVelho <= JANELA_ERROS_NANOS) {", "            if (true) {")],
                                          '3 erros nossos em qualquer intervalo rebaixam (a janela de 1 min nao vale)', 'I10/I11 janela de 1 minuto'),
    'x15_pronto_escreve_entrada_de_outra_thread': ([(MUNDO, "            if (e == null || e.dono != Thread.currentThread()) {\n                cont.somar(Contador.SEM_ENTRADA);\n                return;\n            }\n            e.estado = Estado.PRONTO;", "            if (e == null) {\n                cont.somar(Contador.SEM_ENTRADA);\n                return;\n            }\n            e.estado = Estado.PRONTO;")],
                                                   'pronto() escreve o estado da entrada de OUTRA thread (cruzado)', 'I2 escrita so pelo dono'),
    'x16_sem_finally_dispara_corrigir': ([(MUNDO, "        if (!e.comFinally) {\n            cont.somar(Contador.ANINHADO_SEM_FINALLY);\n            return seguirAninhado(e, ptDoInvolucro);\n        }\n", "")],
                                         'pedido contra entrada "sem finally" (pode ser orfa) dispara a acao do corrigir (Error na geracao)', 'I5 sem finally so conta, em todo modo'),
    # ---- rodada 3 (segunda revisao de concorrencia; y11 e y31 sao mutacoes do revisor)
    'volta_sem_releitura': ([(MUNDO, "        return b.comReleitura();", "        return b;")],
                            'o bilhete da volta (prazo, parada, rebaixamento, A10) nao manda reler o mapa: a carga que a principal fez durante a espera e publicada de novo por cima (bloco perdido)', 'volta rele o mapa'),
    'corpo_original_ignora_marca_cruzado': ([(MUNDO, "            marcaCruzado = pt.marcaCruzado(this, k);", "            marcaCruzado = null;")],
                                            'o corpo ORIGINAL debaixo da marca de cruzado cria entrada "sem finally": o aninhado verdadeiro vira orfa provavel', 'I5 marca de cruzado nao esconde aninhado'),
    'saida_marca_esquece_entrada_do_corpo': ([(MUNDO, "                reg.remove(doCorpo.chave, doCorpo);\n", "")],
                                             'a saida da marca de cruzado nao tira do registro a entrada que o corpo ORIGINAL criou debaixo dela', 'I3 entrada sai no finally'),
    'parada_segunda_chamada_volta_na_hora': ([(PORTAS, "    public void levantarParada() {\n        parada = true;", "    public void levantarParada() {\n        if (parada) {\n            return;\n        }\n        parada = true;")],
                                             'a segunda chamada de levantarParada volta na hora (atalho), com a primeira ainda varrendo: a thread de outro mundo segue esperando', 'parada so volta depois de varrer tudo'),
    'y11_publicar_troca_de_outra_thread': ([(MUNDO, "            if (atual.dono == nova.dono || atual.estado == Estado.DESCARREGANDO) {", "            if (true) {")],
                                           'publicar troca a entrada em transito (ou pronta) de OUTRA thread', 'I3 / cruzado'),
    'y31_drenar_synchronized': ([(MUNDO, "    public int drenar() {", "    public synchronized int drenar() {")],
                                'drenar() e metodo synchronized (sem monitorenter no bytecode): segura o monitor do mundo ao chamar o jogo', 'I1 sem trava nossa (metodo synchronized)'),
    'cancelar_cancela_sincrono': ([(MUNDO, "if (!p.sincrona && p.x == x && p.z == z && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {", "if (p.x == x && p.z == z && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {")],
                                  'cancelar larga tambem o pedido sincrono (quem precisa do chunk recebe null)', 'cancelamento so do assincrono'),
    # ---- passo 5, pendencia 36g
    'cancelar_ignora_runnable': ([(MUNDO, "if (!p.sincrona && p.x == x && p.z == z && p.runnable == runnable && p.tirarDaFila(Pedido.CANCELADO)) {", "if (!p.sincrona && p.x == x && p.z == z && p.tirarDaFila(Pedido.CANCELADO)) {")],
                                 'cancelar larga o pedido assincrono de outra thread com outro Runnable na mesma coordenada (dropQueuedChunkLoad so larga o Runnable informado)', 'cancelamento so do Runnable informado'),
    'remover_mundo_nao_remove': ([(PORTAS, "boolean tirou = mundos.remove(m);", "boolean tirou = mundos.contains(m);")],
                                 'removerMundo diz que tirou mas o mundo fica na lista (a lista so cresce)', 'lista de mundos nao cresce'),
    'remover_mundo_nao_acorda': ([(PORTAS, "            m.rebaixar(Modo.CONTAR, \"mundo descarregado\");\n", "")],
                                 'removerMundo nao acorda o pedido que esperava no mundo descarregado', 'toda espera acaba'),
    'original_direto_nao_contado': ([(MUNDO, "                cont.somar(Contador.ORIGINAL_DIRETO_FORA_DA_PRINCIPAL);\n", "")],
                                    'a carga por originalLoadChunk direto fora da principal nao entra no contador', 'contagem do modo contar'),
}


def aplicar(destino, nome):
    """Aplica as trocas da mutacao em destino/src/main/java21/... ; devolve texto de erro ou None."""
    edits, _, _ = M[nome]
    for arq, de, para in edits:
        caminho = os.path.join(destino, P, arq)
        with open(caminho, encoding='utf-8') as f:
            s = f.read()
        if s.count(de) != 1:
            return 'NAO APLICOU (em %s o trecho aparece %d vezes; atualize a tabela): %r' % (arq, s.count(de), de[:70])
        with open(caminho, 'w', encoding='utf-8') as f:
            f.write(s.replace(de, para))
    return None


def limpar_env():
    env = dict(os.environ)
    env.pop('JAVA_TOOL_OPTIONS', None)
    env.pop('_JAVA_OPTIONS', None)
    env['LC_ALL'] = 'C.UTF-8'
    return env


def compilar_nucleo(w, destino, j21, ponte, cls, env):
    fontes = []
    for raiz, _, nomes in os.walk(os.path.join(destino, 'src/main/java21')):
        fontes += [os.path.join(raiz, n) for n in nomes if n.endswith('.java')]
    fontes.sort()
    if os.path.isdir(cls):
        shutil.rmtree(cls)
    os.makedirs(cls)
    c = subprocess.run([os.path.join(j21, 'bin/javac'), '--release', '21', '-proc:none', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-cp', ponte, '-d', cls] + fontes, capture_output=True, text=True, env=env)
    if c.returncode != 0:
        return 'NAO COMPILOU: ' + (c.stdout + c.stderr)[-400:].replace('\n', ' ')
    return None


def rodar_teste(j21, cp, classe, args, env, limite):
    try:
        r = subprocess.run([os.path.join(j21, 'bin/java'), '-Xmn16m', '-cp', cp, classe] + args, capture_output=True, text=True, env=env, timeout=limite)
    except subprocess.TimeoutExpired:
        return 'passou de %d s (travou)' % limite
    linhas = r.stdout.splitlines()
    falhou = [l.strip() for l in linhas if 'FALHOU' in l and 'RESULTADO' not in l]
    travou = [l.strip() for l in linhas if 'TRAVOU' in l]
    if r.returncode == 0 and not falhou and not travou:
        return None
    if travou:
        return 'TRAVOU (vigia): ' + travou[0][:170]
    if falhou:
        return '%d FALHOU; primeira: %s' % (len(falhou), falhou[0][:200])
    return 'saida %d: %s' % (r.returncode, (r.stdout + r.stderr)[-200:].replace('\n', ' '))


def main():
    if len(sys.argv) < 2:
        sys.exit('uso: mutacoes-porta.py <workspace> [--so-bateria|--so-nucleo|--ensaio] [nome...]')
    w = os.path.abspath(sys.argv[1])
    resto = sys.argv[2:]
    so_bateria = '--so-bateria' in resto
    so_nucleo = '--so-nucleo' in resto
    ensaio = '--ensaio' in resto           # so aplica e compila cada mutacao (confere a tabela; nao roda teste)
    nomes = [a for a in resto if not a.startswith('--')] or list(M)
    for n in nomes:
        if n not in M:
            sys.exit('mutacao desconhecida: %s (as que existem: %s)' % (n, ', '.join(M)))
    j8 = os.environ.get('JAVA8_HOME', '/usr/lib/jvm/java-8-openjdk-amd64')
    j21 = os.environ.get('JAVA21_HOME', '/usr/lib/jvm/java-21-openjdk-amd64')
    if not os.path.exists(os.path.join(j21, 'bin/javac')):
        sys.exit('falta o JDK 21 com javac: %s' % j21)
    saida = os.environ.get('HOSHIE_SAIDA') or tempfile.mkdtemp(prefix='mutacoes-porta-')
    limite_bateria = int(os.environ.get('HOSHIE_TEMPO_BATERIA', '420'))
    env = limpar_env()
    print('[mutacoes] workspace: %s' % w)
    print('[mutacoes] saida: %s' % saida, flush=True)
    base = os.path.join(saida, 'base')
    shutil.rmtree(base, ignore_errors=True)
    os.makedirs(os.path.join(base, 'ponte'))
    os.makedirs(os.path.join(base, 'teste'))
    # ponte (fachada, bytecode 52), nucleo original e testes: compilados uma vez
    c = subprocess.run([os.path.join(j8, 'bin/javac'), '-nowarn', '-encoding', 'UTF-8', '-source', '1.8', '-target', '1.8', '-d', os.path.join(base, 'ponte'),
                        *sorted(glob.glob(os.path.join(w, 'src/main/java/hoshiestar/ponte21/*.java')))],
                       capture_output=True, text=True, env=env)
    if c.returncode != 0:
        sys.exit('ERRO: ponte21 nao compilou: ' + c.stderr[-300:])
    ponte = os.path.join(base, 'ponte')
    orig = os.path.join(base, 'orig')
    shutil.copytree(os.path.join(w, 'src/main/java21'), os.path.join(orig, 'src/main/java21'))
    err = compilar_nucleo(w, orig, j21, ponte, os.path.join(base, 'cls'), env)
    if err:
        sys.exit('ERRO: nucleo original: ' + err)
    fontes_teste = []
    for raiz, _, ns in os.walk(os.path.join(w, 'src/test/j21/java/hoshiestar/teste/porta21')):
        fontes_teste += [os.path.join(raiz, n) for n in ns if n.endswith('.java')]
    c = subprocess.run([os.path.join(j21, 'bin/javac'), '--release', '21', '-proc:none', '-encoding', 'UTF-8', '-Xlint:all', '-Werror',
                        '-cp', os.path.join(base, 'cls'), '-d', os.path.join(base, 'teste')] + sorted(fontes_teste), capture_output=True, text=True, env=env)
    if c.returncode != 0:
        sys.exit('ERRO: testes nao compilaram: ' + (c.stdout + c.stderr)[-400:])
    teste_cp = os.path.join(base, 'teste')

    def testes(cls_dir):
        cp = cls_dir + ':' + teste_cp
        res = {}
        if not so_bateria:
            res['TesteNucleoPorta'] = rodar_teste(j21, cp, 'hoshiestar.teste.porta21.TesteNucleoPorta', [], env, 300)
        if not so_nucleo:
            res['BateriaPorta'] = rodar_teste(j21, cp, 'hoshiestar.teste.porta21.BateriaPorta', ['--mutacao'], env, limite_bateria)
        return res

    if ensaio:
        ruins = 0
        for n in nomes:
            d = os.path.join(saida, n)
            shutil.rmtree(d, ignore_errors=True)
            shutil.copytree(os.path.join(w, 'src/main/java21'), os.path.join(d, 'src/main/java21'))
            err = aplicar(d, n) or compilar_nucleo(w, d, j21, ponte, os.path.join(d, 'cls'), env)
            ruins += 1 if err else 0
            print('%-44s %s' % (n, err or 'aplica e compila'), flush=True)
        print('[mutacoes] ensaio: %d de %d com problema' % (ruins, len(nomes)))
        sys.exit(0 if ruins == 0 else 1)
    print('[mutacoes] controle (nucleo sem defeito)...', flush=True)
    ctl = testes(os.path.join(base, 'cls'))
    if any(v for v in ctl.values()):
        sys.exit('ERRO: o controle falhou, nao ha como medir as mutacoes: %s' % ctl)
    print('[mutacoes] controle: passou nos dois testes', flush=True)
    sobreviveram = 0
    linhas = []
    for n in nomes:
        edits, oque, inv = M[n]
        d = os.path.join(saida, n)
        shutil.rmtree(d, ignore_errors=True)
        shutil.copytree(os.path.join(w, 'src/main/java21'), os.path.join(d, 'src/main/java21'))
        err = aplicar(d, n)
        if err:
            res = {'aplicar': err}
        else:
            err = compilar_nucleo(w, d, j21, ponte, os.path.join(d, 'cls'), env)
            res = {'compilar': err} if err else testes(os.path.join(d, 'cls'))
        pegos = [k for k, v in res.items() if v]
        if 'aplicar' in res or 'compilar' in res:
            veredito = 'NAO MEDIU: ' + list(res.values())[0]
            sobreviveram += 1
        elif pegos:
            veredito = 'PEGA por ' + ' e '.join(pegos)
        else:
            veredito = 'SOBREVIVEU'
            sobreviveram += 1
        linhas.append((n, veredito, inv))
        print('%-40s %s\n    defeito: %s\n    invariante: %s' % (n, veredito, oque, inv), flush=True)
        for k, v in res.items():
            if v:
                print('      %s: %s' % (k, v), flush=True)
    print('')
    print('[mutacoes] TABELA')
    for n, v, inv in linhas:
        print('| %-40s | %-48s | %s |' % (n, v, inv))
    print('[mutacoes] %d defeito(s), %d pego(s), %d nao pego(s)' % (len(nomes), len(nomes) - sobreviveram, sobreviveram))
    sys.exit(0 if sobreviveram == 0 else 1)


if __name__ == '__main__':
    main()
