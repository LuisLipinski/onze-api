# Partidas simultâneas e jogadores ocupados

Um membro já escalado em uma partida `IN_PROGRESS` não pode compor os times
nem iniciar outra partida simultaneamente. A API retorna HTTP 409 com código
`PLAYER_ALREADY_IN_LIVE_MATCH` e os nomes dos jogadores indisponíveis. O mobile
exibe a mensagem na formação dos times ou no modal de início, permitindo corrigir
a escalação. Presença em partidas futuras continua permitida.

A disponibilidade é consultada na geração e novamente no início, pois a escalação
pode ter sido preparada antes de outro jogo começar. Os inícios bloqueiam as
linhas dos usuários em ordem estável durante a transação; duas solicitações
simultâneas não podem iniciar partidas com os mesmos jogadores. O término da
primeira partida libera os participantes para o próximo jogo.

Os jogadores artificiais das ferramentas de development pertencem à partida
em que foram gerados. A geração cria identidades novas e vincula presenças
pendentes, sem confirmar participação automaticamente. Adicionar ao jogo,
aplicar cenários, consultar e remover dados de teste usam esse conjunto da partida.
Os participantes e escalações de outras partidas são preservados. A geração em
uma partida já iniciada é rejeitada.

Regressões de integração com PostgreSQL exercitam duas partidas simultâneas
do mesmo grupo com jogadores distintos, dois conjuntos independentes de jogadores
de teste, o gol persistido na primeira partida e o placar da segunda inalterado.
Outros casos conferem o aviso com o nome do membro ocupado, a revalidação de uma
escalação pronta, a liberação após o término e a disputa entre dois inícios.
Os testes HTTP e Android correspondentes ficam em `onze-automation`.
