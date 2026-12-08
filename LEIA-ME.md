# Pedidos da Mãe — passo a passo

O que o app faz:
1. Quando chega notificação de pedido (Keeta, 99 ou iFood), FALA em voz alta: "Chegou um pedido da Kita / do noventa e nove".
2. Quando ela abre o pedido dentro do app de delivery, aparece um botão verde grande "IMPRIMIR PEDIDO". Ao tocar, o app lê o texto da tela e imprime a comanda.
3. A impressora fica conectada só neste app.
4. Guarda os pedidos impressos e mostra o total a receber do dia (e imprime o fechamento).

IMPORTANTE: este código NÃO foi compilado nem testado por mim. A primeira montagem pode dar erro; me mande a mensagem de erro que eu corrijo.

---------------------------------------------------------------
## PARTE 1 — Colocar o código no GitHub (pelo navegador do celular)

1. Entre em github.com e crie a conta (e-mail + senha).
2. Toque em "+" > "New repository". Nome: pedidos-mae. Marque "Public". Toque em "Create repository".
3. Na página do repositório: "Add file" > "Create new file".
4. No campo do nome, digite o CAMINHO exato (as barras criam as pastas sozinhas), cole o conteúdo do arquivo correspondente e toque em "Commit changes" > "Commit changes".
5. Repita para os 7 arquivos:

| Arquivo desta pasta                    | Caminho no GitHub                                          |
|----------------------------------------|------------------------------------------------------------|
| 01-settings.gradle.kts                 | settings.gradle.kts                                        |
| 02-build.gradle.kts                    | build.gradle.kts                                           |
| 03-app-build.gradle.kts                | app/build.gradle.kts                                       |
| 04-AndroidManifest.xml                 | app/src/main/AndroidManifest.xml                           |
| 05-accessibility_service_config.xml    | app/src/main/res/xml/accessibility_service_config.xml      |
| 06-App.kt                              | app/src/main/java/com/pedidosmae/App.kt                    |
| 07-build.yml                           | .github/workflows/build.yml                                |

(Se você tiver computador ou conseguir enviar pasta, o arquivo pedidos-mae.zip já tem tudo na estrutura certa.)

## PARTE 2 — Montar o app (o GitHub faz isso de graça)

1. No repositório, abra a aba "Actions". Se pedir, toque em "I understand my workflows, enable them".
2. Clique em "Montar APK" > "Run workflow" (ou ele roda sozinho ao salvar o último arquivo).
3. Espere uns 3 a 6 minutos. Bolinha verde = deu certo. Bolinha vermelha = deu erro: abra, copie a mensagem de erro e me mande.
4. Abra a execução que ficou verde e, no fim da página, em "Artifacts", baixe "PedidosMae-apk". Vem num arquivo .zip: abra com o Gerenciador de Arquivos do Xiaomi e extraia. Dentro está o app-debug.apk.
   (Para baixar artifacts o GitHub exige estar logado.)

## PARTE 3 — Instalar no celular dela

1. Mande o app-debug.apk para o celular dela (WhatsApp, por exemplo) e toque nele.
2. O Android vai pedir para permitir instalar de "fontes desconhecidas": permita.
3. Se o Xiaomi avisar de segurança, toque em "Instalar mesmo assim".

## PARTE 4 — Configurar (uma vez só, no celular dela)

Abra o app "Pedidos da Mãe". Siga na ordem:

1. **Configurações restritas** (Android 13 ou mais novo): toque em "Abrir: informações deste app", toque nos 3 pontinhos no canto e em "Permitir configurações restritas". Sem isso, o Android bloqueia os próximos passos.
2. **Acesso às notificações**: toque no botão, ache "Pedidos da Mãe - aviso por voz" e ative.
3. **Acessibilidade**: toque no botão, ache "Pedidos da Mãe - botão imprimir" (pode estar em "Apps instalados") e ative.
4. **Impressora**: ligue a impressora, vá em Configurações > Bluetooth do celular e pareie com ela (senha costuma ser 0000 ou 1234). Depois, no app, toque em "Escolher impressora" e selecione a KA-1445 / Mini Printer. Dê a permissão que pedir.
5. Toque em "Teste de comanda": deve sair uma comanda de exemplo. Se o texto sair cortado ou muito estreito, troque a largura do papel (58 mm / 80 mm).
6. Toque em "Testar voz" para ouvir o aviso. Se não falar, instale/ative a voz em português em Configurações > Idioma > Saída de texto para fala.

## PARTE 5 — Deixar o Xiaomi sem matar o app (muito importante)

- Configurações > Apps > Gerenciar apps > Pedidos da Mãe > "Economia de bateria" > **Sem restrições**.
- Ainda ali: ative **Iniciar automaticamente** (Autostart).
- Na tela de apps recentes, toque no app e escolha "Bloquear/Fixar" (cadeado).
- Faça o mesmo (sem restrições de bateria) para o Keeta e o 99.
- Volume de mídia/alarme do celular alto: o aviso de voz usa o volume de alarme.

## PARTE 6 — Primeiro teste real

1. Peça um pedido de teste ou espere um pedido real. Quando a notificação chegar, o celular deve falar "Chegou um pedido da Kita" (ou do noventa e nove).
2. Na seção "3) Apps de delivery reconhecidos" do app, confira se aparece KEETA e 99. Se aparecer um app com "é qual?", toque no nome certo.
3. Abra o pedido dentro do app de delivery. O botão verde "IMPRIMIR PEDIDO" deve aparecer na lateral direita.
4. Toque nele. Sai a comanda. Por padrão ela imprime também o "TEXTO DA TELA" no final, para eu ver o que o app conseguiu ler. Me mande uma foto da comanda impressa (ou o que saiu) que eu ajusto a leitura de número, cliente, talher, minutos e valor.
5. Se o app tiver itens fora da parte visível da tela, role a tela até aparecerem antes de tocar em imprimir (o app só lê o que está visível).

## Limitações conhecidas

- A leitura da tela depende de como Keeta e 99 mostram o texto; se algum campo não for achado, a comanda imprime "TALHER: NAO INFORMADO", sem minutos, etc. É normal na 1ª versão.
- A impressora imprime sem acentos (por segurança de compatibilidade).
- O "dia" do caixa vira às 5h da manhã (para pegar o movimento da noite inteira).
- Se alguma plataforma bloquear a leitura de tela, o botão imprime sem itens; me avise.
- O botão e a leitura de tela só funcionam para os apps reconhecidos (seção 3 do app).
