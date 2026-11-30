#!/usr/bin/env python3
"""Envoltorio de teste (7b, testador) do tools/bot_anda.py, SEM mudar o bot: igual, mas `aberturas` NEGATIVO em
`BAU <nome> x y z ticks -N` quer dizer: abre N vez(es), espera os ticks, fecha e NAO quebra (o bau fica no mundo), para
dar para olhar o bau fechado de novo depois de aberto. Tudo o mais (pacotes, conferencia pelo que o servidor devolve) e do
bot_anda.py."""
import os
import sys
sys.path.insert(0, os.environ.get("HOSHIE_TOOLS", "/home/user/Hoshiestar/tools"))
import bot_anda as B


class Ciclo(B.CicloBau):
    def __init__(self, x, y, z, ticks=40, aberturas=1):
        self.sem_quebrar = aberturas < 0
        super().__init__(x, y, z, ticks, abs(aberturas))

    def passo(self, bot):
        if self.sem_quebrar and self.fase == "fechada" and self.cont >= 1 and self.feitas >= self.aberturas:
            self.log.append("fechado e deixado no mundo (envoltorio 7b: sem quebrar)")
            self.fase, self.ok = "fim", True
            return
        super().passo(bot)


B.CicloBau = Ciclo
if __name__ == "__main__":
    B.main()
