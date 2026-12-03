# Monitor de Apps (Android)

App simples que mostra:

- **Mais consumo**: apps que ficaram mais tempo ativos nos últimos 7 dias (na tela + rodando em segundo plano), que costumam ser os que mais gastam bateria.
- **Não uso**: apps instalados por você que não são abertos há 30, 60, 90, 180 ou 365 dias. Toque no app para ir direto à tela de desinstalar.
- **Limpeza**: cache de cada app (com atalho para limpar), APKs esquecidos, arquivos grandes e pastas vazias para apagar, e quanto de RAM e armazenamento está em uso.
- **Bateria do sistema**: atalho para a tela oficial de uso de bateria do Android, que mostra o percentual exato.

## Como gerar o APK pelo GitHub (sem instalar nada no PC)

1. Crie um repositório novo no GitHub (pode ser privado).
2. Envie todos os arquivos desta pasta, **incluindo a pasta `.github`** (ela é oculta, então confira se foi junto).
3. Abra a aba **Actions** do repositório. A automação "Gerar APK" roda sozinha a cada envio (ou clique em "Run workflow").
4. Quando terminar (bolinha verde, uns 3 a 5 minutos), clique na execução e baixe o arquivo **MonitorApps-apk** no fim da página.
5. Descompacte o .zip, passe o `app-debug.apk` para o celular e instale (o Android vai pedir para permitir instalação de fontes desconhecidas).

## Primeiro uso

Ao abrir, o app pede o **Acesso ao uso**. Toque no botão, ache "Monitor de Apps" na lista, ative e volte para o app.

## Limitações do Android

- O Android não deixa apps comuns lerem o percentual exato de bateria de cada app (isso é reservado ao sistema). Por isso o ranking usa o tempo ativo como estimativa, e o botão "Bateria do sistema" mostra o número oficial.
- O histórico de uso é guardado pelo próprio Android. Em alguns celulares ele é apagado depois de alguns meses ou após reiniciar/atualizar o sistema, então um app pode aparecer como "sem registro de uso" mesmo que você tenha usado há muito tempo.
- Apps de sistema (que vêm de fábrica) ficam fora da lista "Não uso", porque normalmente não dá para desinstalá-los.
