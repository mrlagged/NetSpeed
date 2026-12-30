# NetSpeed

Monitor local de tráfego para Android 10 ou superior. O painel mostra download, upload e volume observado durante a sessão. O padrão é medir dados móveis. Em Ajustes você pode escolher todas as redes, trocar a unidade ou exibir só o download na taxa principal.

## Como testar

1. No GitHub Actions, abra uma execução bem-sucedida de **NetSpeed Android**, baixe `NetSpeed-debug` e extraia o APK de teste. Confira `SHA256SUMS`. O pacote inclui arm64-v8a e x86_64. É uma compilação de depuração, não uma versão de produção. A chave de depuração pode mudar entre execuções; desinstalar a versão antiga apaga as preferências.
2. Abra o app. O painel ao vivo não depende do Acesso ao uso nem de notificações. Sem tráfego móvel, o valor pode ficar em zero mesmo usando Wi-Fi. Ao mudar a origem dos contadores, a sessão recomeça.
3. Toque em **Iniciar notificação** para continuar fora do painel. Permita notificações quando solicitado. O Android decide onde desenhar o ícone; não há garantia de posição junto ao 5G. Use **Parar** na notificação ou no painel. O painel aberto continua medindo.
4. Para consultar hoje e o ciclo atual, conceda opcionalmente **Acesso ao uso**. O histórico é móvel, agregado entre chips, pode ter atraso e não substitui a fatura. A franquia em GB decimais é informativa. Em meses curtos, a renovação cai no último dia disponível.

O modo adaptativo mede a cada segundo e passa a cinco segundos depois de dez segundos sem tráfego. Ao apagar a tela, as amostras periódicas param. O volume da pausa não entra na sessão; o histórico é consultado separadamente. Não há envio de métricas, permissão de Internet ou necessidade de root.

## Código e validação

- `core/`: motor Rust para taxas, soma da sessão e cadência, exposto por JNI. `cargo test --locked --manifest-path core/Cargo.toml` testa o núcleo.
- `app/`: Kotlin, XML e ViewBinding. SDK mínimo 29, alvo 35. O serviço é iniciado pelo usuário e usa o tipo `specialUse`.
- `.github/workflows/android.yml`: JDK 17, Gradle 8.11.1 e NDK 28.1.13356709. Antes do Gradle, o fluxo gera as duas bibliotecas `libnetspeed.so` em `app/src/main/jniLibs/`. Elas não são versionadas.
- `ci/verify.py`: exclusivo do emulador descartável da CI (API 35). Instala o APK e os testes, exercita o serviço e coleta capturas e resultados em `evidencias`. Verifique a conclusão do fluxo, não só a presença do APK.

O posicionamento e a legibilidade na One UI, o consumo de energia e o uso real de memória precisam ser verificados no aparelho. Não há chave de produção neste repositório.
