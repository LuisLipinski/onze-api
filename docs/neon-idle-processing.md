# Processamento em segundo plano e suspensão da Neon

O Render pode ficar ligado continuamente sem manter o PostgreSQL ativo. O tick de
`MatchBackgroundTasks` continua a cada minuto, mas verifica somente o relógio e uma
revisão em memória quando não existe trabalho previsto. Nesse caso não chama os
serviços, os repositórios nem solicita uma conexão.

Após o processamento, a agenda considera:

- abertura da presença e início das próximas rodadas, inclusive séries semanais;
- prazos de inscrição e pagamento, respeitando a regra de expirar após o horário;
- lembretes às 09:00 no fuso da partida, entre o dia seguinte à abertura e a véspera do jogo;
- encerramento automático dos jogos antigos sem períodos após três horas;
- a próxima tentativa de notificações de partidas e de exclusão de grupos.

Alterações JPA em partidas, séries, presenças, membros e nas duas filas invalidam a
agenda somente após o commit. O próximo tick recalcula o trabalho sem esperar pela
reconciliação. O listener não executa SQL. Alterações durante o processamento não
são perdidas; podem provocar uma checagem adicional no tick seguinte. Os eventos ao
vivo continuam com envio imediato após o commit pelo listener já existente.

A agenda é reconstruída na primeira execução após cada reinício. Falhas no
processamento ou no planejamento são tentadas novamente no tick seguinte. A fila
persistida, suas tentativas, a deduplicação e os lotes de 25 permanecem responsáveis
pela recuperação de notificações.

`MATCH_PROCESSING_RECONCILIATION_INTERVAL` controla a varredura de segurança,
com padrão `PT6H`. Essa varredura recupera alterações que não passaram pelos
listeners JPA, como SQL manual. O padrão é destinado ao serviço atual com uma
instância. Antes de usar várias instâncias, compartilhe a invalidação entre elas
ou ajuste a reconciliação ao atraso aceitável para alterações feitas por outra
instância. Escritas em massa por JPQL/SQL também precisam invalidar explicitamente
a agenda se forem adicionadas no futuro.

O Hikari utiliza `minimum-idle=0`, `idle-timeout=60000` e `keepalive-time=0`,
permitindo fechar conexões sem uso em aproximadamente 60 a 90 segundos. O limite
do pool é 5 e pode ser configurado por `DATABASE_MAX_POOL_SIZE`. O readiness do
Render inclui somente `readinessState` e não testa o banco. Acesso ao endpoint
geral `/actuator/health` ainda pode consultar o banco; monitores devem usar
`/actuator/health/readiness`.

Não há alteração de plano, faturamento ou configuração da Neon. A suspensão depende
da configuração do provedor e de não haver consultas de outros clientes. Horários
agendados e uso real do aplicativo continuarão despertando o banco quando necessário.

## Verificação

`BackgroundWorkIntegrationTest` executa contra PostgreSQL pelo Testcontainers,
valida consultas de planejamento e callbacks após commit/rollback e comprova que
ticks ociosos e readiness não preparam SQL nem abrem conexões Hibernate. Os testes
unitários cobrem horários, retries, reinício, concorrência e seis horas de ticks sem
acesso aos serviços de banco. As suítes existentes continuam verificando os fluxos
de presença, pagamentos, lista de espera, partidas e notificações.

Após o deploy, conferir no log `Background work completed` o próximo horário de
varredura. Sem atividade nem vencimentos próximos, aguardar o fechamento das
conexões e a suspensão automática da Neon, sem manter o editor SQL consultando o
banco. Criar/alterar uma partida deve invalidar a agenda no próximo tick; os prazos
continuam validados pelas regras existentes durante as requisições. Confirmar
presença, pagamento, lembrete e eventos ao vivo com o APK já instalado.
