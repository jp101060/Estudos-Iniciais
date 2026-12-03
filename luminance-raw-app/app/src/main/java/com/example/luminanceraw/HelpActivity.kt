package com.example.luminanceraw

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** "Como funciona": a ciência por trás do app, em linguagem simples, e as limitações. */
class HelpActivity : Activity() {

    private lateinit var col: LinearLayout
    private val d get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private fun add(v: View, top: Int = 0) {
        col.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) })
    }

    private fun h1(s: String) = add(TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f); setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.rgb(20, 20, 20))
    })

    private fun h2(s: String) = add(TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.rgb(13, 71, 161))
    }, 22)

    private fun p(s: String) = add(TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setLineSpacing(0f, 1.18f)
        setTextColor(Color.rgb(40, 40, 40))
    }, 8)

    private fun bullets(vararg items: String) {
        for (i in items) add(TextView(this).apply {
            text = "•  $i"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setLineSpacing(0f, 1.15f)
            setTextColor(Color.rgb(40, 40, 40)); setPadding(dp(8), 0, 0, 0)
        }, 5)
    }

    private fun box(s: String, bg: Int, fg: Int = Color.rgb(30, 30, 30)) = add(TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f); setLineSpacing(0f, 1.15f)
        setTextColor(fg); setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(10).toFloat() }
    }, 10)

    private fun step(s: String, bg: Int, fg: Int = Color.WHITE) = add(TextView(this).apply {
        text = s; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(fg); gravity = android.view.Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dp(8).toFloat() }
    }, 4)

    private fun arrow() = add(TextView(this).apply {
        text = "▼"; gravity = android.view.Gravity.CENTER; setTextColor(Color.GRAY)
    }, 2)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(16), dp(16), dp(32)) }
        setContentView(ScrollView(this).apply { addView(col); setBackgroundColor(Color.WHITE) })

        val blue = Color.rgb(227, 242, 253)
        val yellow = Color.rgb(255, 248, 225)
        val red = Color.rgb(255, 235, 238)
        val green = Color.rgb(232, 245, 233)

        h1("Como este app funciona")
        p("Este guia explica, sem pressupor nenhum conhecimento técnico, por que uma foto comum NÃO serve para medir luz, o que o app faz de diferente e até onde dá para confiar nos números.")

        // ---------------------------------------------------------------- 1
        h2("1. A ideia em uma frase")
        box("Quando você tira uma foto, o celular “embeleza” a imagem: muda o brilho, o contraste, as cores, apaga ruído e realça bordas. " +
            "Isso é ótimo para ficar bonito e péssimo para medir. Este app pede ao sensor os números originais — proporcionais à quantidade de luz — " +
            "e mostra exatamente eles.", blue)

        // ---------------------------------------------------------------- 2
        h2("2. Como uma câmera “enxerga”")
        p("O sensor de um celular é uma grade com milhões de minúsculos “baldes de chuva” (os pixels). Durante a exposição, cada balde recolhe " +
            "partículas de luz (fótons) e as converte em cargas elétricas (elétrons). Quanto mais luz, mais cheio o balde.")
        p("No fim da exposição, um conversor lê o nível de cada balde e escreve um número inteiro: o valor digital (DN, “digital number”). " +
            "Um sensor de 10 bits tem 1024 degraus possíveis, um de 12 bits tem 4096, e assim por diante.")
        bullets(
            "Mais luz → balde mais cheio → número maior. Dobrar a luz dobra o número. Isso é a LINEARIDADE, a propriedade que a medição precisa.",
            "Balde transbordando = SATURAÇÃO. Passou do máximo, o número para de subir e a informação se perdeu.",
            "Mesmo no escuro total há um número pequeno diferente de zero: é o NÍVEL DE PRETO, uma compensação eletrônica que o app subtrai.",
        )

        // ---------------------------------------------------------------- 3
        h2("3. Cada pixel só vê UMA cor")
        p("Os pixels não distinguem cores. Para obter cor, o fabricante coloca na frente de cada pixel um minúsculo filtro vermelho, verde ou azul, " +
            "em um padrão repetido chamado mosaico de Bayer. Há o dobro de pixels verdes porque o olho humano é mais sensível ao verde.")
        add(BayerDiagramView(this), 10)
        p("Uma foto colorida “normal” é construída DEPOIS: o celular adivinha, para cada pixel, as duas cores que faltam olhando os vizinhos (demosaico). " +
            "Aqui, no modo “Mosaico bruto”, você vê os pixels reais, cada um com a sua cor, sem adivinhação.")

        // ---------------------------------------------------------------- 4
        h2("4. O que o celular faz por baixo dos panos")
        p("Entre o sensor e o JPEG existe um pequeno computador especializado, o ISP (processador de sinal de imagem). Ele refaz a imagem em muitas etapas:")
        step("Luz", Color.rgb(96, 125, 139))
        arrow()
        step("Sensor + conversor → números lineares  (RAW)", Color.rgb(46, 125, 50))
        arrow()
        step("Demosaico (inventa as 2 cores que faltam)", Color.rgb(120, 144, 156))
        step("Redução de ruído (borra detalhes finos)", Color.rgb(120, 144, 156))
        step("Nitidez (cria bordas mais fortes que as reais)", Color.rgb(120, 144, 156))
        step("Balanço de branco e matriz de cor", Color.rgb(120, 144, 156))
        step("HDR / vários quadros somados e alinhados", Color.rgb(120, 144, 156))
        step("Curva de tons e gama (distorce o brilho de propósito)", Color.rgb(120, 144, 156))
        step("Compressão JPEG (descarta informação)", Color.rgb(120, 144, 156))
        arrow()
        step("Foto final", Color.rgb(96, 125, 139))
        p("Exemplo concreto da curva de tons: um objeto que emite 50% da luz máxima aparece na foto com cerca de 73% do valor máximo, porque a curva clareia as sombras para parecer natural. " +
            "Se você medir o brilho pela foto, o número NÃO é proporcional à luz. Já o RAW, sim.")
        box("Este app trabalha no ponto verde da lista: os números lineares do sensor. Todas as etapas cinzas são ignoradas ou desligadas.", green)

        // ---------------------------------------------------------------- 5
        h2("5. O que o app faz, passo a passo")
        bullets(
            "Usa a interface Camera2 do Android, a mesma que apps profissionais usam, que permite pedir o formato RAW_SENSOR (16 bits por pixel, dos quais só 10 a 14 são significativos).",
            "Coloca tudo em manual: sem exposição automática, sem balanço de branco automático, sem foco automático. Você escolhe ISO, tempo de exposição e foco.",
            "Pede ao celular que DESLIGUE redução de ruído, nitidez, correção de sombreamento da lente, correção de distorção, correção de pixels quentes e estabilização óptica (quando o aparelho permite; veja o Diagnóstico).",
            "Recebe uma imagem de milhões de números em um fluxo contínuo e desenha a tela ELE MESMO: subtrai o nível de preto, usa o canal verde e converte o valor linear em um tom de cinza. Não existe nenhuma etapa de embelezamento.",
            "Gravar salva o quadro como DNG (o formato RAW padrão da Adobe, que programas como Lightroom, RawTherapee, LibRaw e Python/rawpy abrem) mais um arquivo JSON com ISO, exposição, nível de preto, nível de branco e outros detalhes.",
        )
        box("A tela é uma miniatura: para ser fluida, o app amostra um bloco de pixels a cada poucos. As estatísticas da ROI (o quadrado branco), porém, usam TODOS os pixels dentro dele, em resolução total.", yellow)

        // ---------------------------------------------------------------- 6
        h2("6. Como ler a tela")
        bullets(
            "Cinza linear: o brilho mostrado é proporcional à luz. Parece escuro porque nosso olho espera a curva de gama; use o controle “Brilho de exibição” (só muda a tela, nunca os dados).",
            "Cinza com gama: o mesmo dado, com uma curva só para ficar parecido com o que o olho vê.",
            "Falsa cor: azul = pouca luz, verde = meio, amarelo/vermelho = muita luz. Boa para ver gradientes.",
            "Mosaico bruto: pixels reais do sensor, cada um tingido pela cor do seu filtro.",
            "Zebra: MAGENTA = pixel saturado (o balde transbordou; o número não vale). AZUL PURO = abaixo do nível de preto.",
            "Histograma: quantos pixels existem em cada nível de luz (eixo vertical em escala logarítmica). Se a última barra ficar magenta, há saturação.",
            "ROI (quadrado): toque na imagem para movê-lo. Os números mostrados abaixo valem para a região dentro dele.",
            "DN e % da escala: o valor em unidades digitais e quanto isso representa do máximo do sensor. Para medir bem, fique entre cerca de 20% e 80%.",
            "σ e SNR: o desvio-padrão dentro da ROI e a relação sinal-ruído em decibéis. Quanto maior o SNR, mais confiável a média.",
        )

        // ---------------------------------------------------------------- 7
        h2("7. Receita para medir luminosidade direito")
        bullets(
            "Fixe o celular em um suporte rígido. Qualquer movimento ou mudança de distância muda a medição.",
            "Use o MENOR ISO possível. O ISO é um ganho eletrônico: ISO alto amplifica sinal E ruído e faz o sensor saturar mais cedo. Ajuste o brilho pelo tempo de exposição.",
            "Escolha a exposição para que a ROI fique entre 20% e 80% da escala e sem magenta.",
            "Evite luz pulsante: LEDs com PWM, telas e lâmpadas fluorescentes piscam. Use tempos de exposição múltiplos de 1/120 s (rede de 60 Hz) ou 1/100 s (50 Hz), ou uma fonte contínua.",
            "Deixe o celular ligado com a câmera aberta por 5 a 10 minutos antes de medir: o sensor esquenta e o ruído térmico muda ao longo do tempo.",
            "Grave um conjunto “Dark” (lente tampada, mesmo ISO e exposição) para medir o ruído do próprio sensor no escuro.",
            "Grave um conjunto “Flat” (superfície uniforme) para medir a vinheta: lentes deixam as bordas mais escuras que o centro, e isso é um erro sistemático que se pode corrigir depois.",
            "Rode o “Teste de linearidade” para verificar, no seu aparelho, se dobrar a luz realmente dobra o número.",
            "Para obter cd/m², calibre o K com um alvo medido por um luminancímetro de referência.",
            "Grave vários quadros: a média de N quadros reduz o ruído aleatório por um fator √N (16 quadros = 4 vezes menos ruído).",
        )

        // ---------------------------------------------------------------- 8
        h2("8. De onde vêm os erros (a ciência do ruído)")
        bullets(
            "Ruído de disparo: a luz chega em partículas, de forma aleatória, como chuva. Se um pixel coleta N elétrons, a incerteza é de √N. Não depende da câmera; é física. Por isso mais luz = medição relativamente mais precisa.",
            "Ruído de leitura: a eletrônica que lê cada balde adiciona uma pequena incerteza fixa. Domina no escuro.",
            "Corrente escura: mesmo sem luz o calor gera elétrons. Dobra aproximadamente a cada 6 a 8 °C. É o que o “Dark” mede.",
            "Não uniformidade entre pixels e vinheta da lente: pixels e posições diferentes respondem de modo um pouco diferente à mesma luz. É o que o “Flat” mede.",
            "Quantização: o conversor só escreve números inteiros, o que limita a resolução em sinais muito fracos.",
            "Saturação: acima do máximo não há informação.",
        )
        p("Em câmeras industriais, esse tipo de caracterização segue um padrão internacional, o EMVA 1288. O app não implementa o EMVA 1288 completo, mas o teste de linearidade, o dark e o flat são os primeiros degraus dessa mesma escada.")

        // ---------------------------------------------------------------- 9
        h2("9. Limitações — leia com atenção")
        box("Este app NÃO transforma o celular em um luminancímetro certificado. Ele dá acesso ao dado mais cru que o Android oferece e ferramentas para verificar sua qualidade.", red)
        bullets(
            "Nem todo celular serve. É preciso que a câmera traseira declare RAW e controle manual do sensor e que o fabricante libere isso a apps de terceiros. Veja o “Diagnóstico”.",
            "“RAW” do celular nem sempre é 100% cru. Alguns fabricantes aplicam correções dentro do próprio sensor ou do chip antes de entregar o RAW (pixels defeituosos, redução de ruído, reconstrução de mosaico em sensores de pixels agrupados). O app não tem como ver isso por fora. Por isso existem o teste de linearidade e o dark: eles revelam sinais desse processamento.",
            "Se o app pede para desligar um processamento e o aparelho não permite, isso aparece no Diagnóstico (✗) e na linha de status (modos reportados pela câmera). Neste caso o dado está menos cru do que o ideal.",
            "Faixa dinâmica pequena. Um sensor de 10 a 12 bits cobre de 1000 a 4000 níveis; um luminancímetro profissional cobre muito mais. Para cenas com contraste enorme é preciso combinar exposições diferentes.",
            "A sensibilidade do sensor à cor não é igual à do olho humano. A luminância fotométrica (cd/m²) é definida pela curva de sensibilidade do olho (V(λ)). O sensor responde ao espectro de outra forma, então fontes de cor muito diferente (LEDs azuis, lâmpadas de sódio) geram erro. Calibre o K com o mesmo tipo de luz que vai medir.",
            "O ISO não é perfeitamente linear. Parte do ganho é analógica e parte digital, e pode mudar em degraus. O app normaliza por ISO, mas o melhor é calibrar e medir sempre com o mesmo ISO.",
            "A temperatura altera o ruído e pequenas derivas. O Android não expõe a temperatura do sensor; o app grava apenas a temperatura da bateria como indicador grosseiro de aquecimento.",
            "Luz parasita dentro da lente (reflexos, flare) soma luz onde não deveria e é impossível de eliminar por software.",
            "Obturador rolante: o sensor lê as linhas em sequência, então objetos em movimento ou luz pulsante geram faixas e distorções. Meça cenas estáticas.",
            "Pré-visualização limitada: exposição máxima de 100 ms na tela ao vivo (para manter a taxa de quadros), taxa de quadros dependente do aparelho e miniatura amostrada. Os números da ROI são calculados em resolução total, mas a tela é uma versão reduzida.",
            "Tela do celular e outras fontes de luz “próprias” costumam cintilar. Se o resultado oscilar, é provável que a fonte esteja piscando.",
            "Arquivos DNG gerados pelo Android podem conter instruções (opcodes) que programas de edição aplicam ao abrir, como correção de sombreamento. Os pixels gravados continuam crus, mas o programa pode mostrar algo diferente da tela do app. Para análise científica, leia os pixels diretamente (por exemplo, com rawpy) e use seu próprio flat.",
            "Precisão realista: com calibração, suporte fixo, luz estável e mesma temperatura, diferenças relativas de poucos por cento são plausíveis. Valores absolutos dependem inteiramente da qualidade da sua referência. Não use para fins legais, normativos ou de segurança sem validação com equipamento certificado.",
        )

        // ---------------------------------------------------------------- 10
        h2("10. Onde ficam os arquivos")
        p("Em Download/LuminanceRAW/<data_hora_tipo>/ — cada quadro gera um .dng e um .json com o mesmo nome. O teste de linearidade também grava um resumo em texto. " +
            "No computador, o repositório do projeto inclui scripts em Python (pasta analysis) que subtraem preto, dark e flat e calculam a luminância relativa.")

        // ---------------------------------------------------------------- 11
        h2("11. Glossário rápido")
        bullets(
            "DN: unidade digital; o número que o sensor entrega.",
            "ISO: ganho eletrônico aplicado antes da conversão em número.",
            "Exposição: tempo em que o sensor recolhe luz.",
            "RAW: dados quase diretos do sensor, antes do embelezamento.",
            "DNG: formato de arquivo padrão para guardar RAW.",
            "Nível de preto: valor digital que corresponde a “nenhuma luz”.",
            "Nível de branco: valor digital máximo antes da saturação.",
            "Mosaico de Bayer (CFA): padrão de filtros vermelho, verde e azul sobre os pixels.",
            "ISP: processador que transforma o RAW em foto bonita.",
            "SNR: razão sinal-ruído; quanto maior, melhor.",
            "Dark frame: imagem com a lente tampada, mede o ruído do sensor.",
            "Flat field: imagem de superfície uniforme, mede vinheta e diferenças entre pixels.",
            "ROI: região de interesse onde as estatísticas são calculadas.",
            "Gama: curva que clareia as sombras para a imagem parecer natural.",
        )
    }
}
