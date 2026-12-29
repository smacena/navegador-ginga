//! Nucleo Rust do Navegador do Ginga.
//!
//! Modo 1 (extracao sem navegador): busca HTTP/HTTPS direta e parser
//! HTML, devolvendo texto e links filtrados com teto de tamanho — o
//! caminho mais parecido com o `obscura fetch`, sem WebView, sem
//! pintura e com memoria minima. O filtro aqui e o que economiza
//! tokens: so o trecho relevante volta para o agente.

use scraper::{Html, Selector};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::time::Duration;

/// Teto padrao de caracteres de texto devolvidos numa extracao.
pub const MAX_TEXT_PADRAO: usize = 6_000;
/// Teto de links devolvidos numa extracao.
pub const MAX_LINKS: usize = 60;
/// Teto de bytes baixados no modo 1 (protege memoria e dados moveis).
pub const MAX_BYTES: usize = 2_000_000;
/// Tetos de complexidade do HTML: pagina hostil com dezenas de
/// milhares de nos aninhados nao vira CPU/memoria sem limite no
/// parser nem nos seletores. Passou, erro claro (e o modo 2 tenta).
pub const MAX_NOS_HTML: usize = 60_000;
pub const MAX_PROFUNDIDADE_HTML: usize = 512;
/// Prazo pratico da extracao depois do parse (seletores/texto).
pub const PRAZO_EXTRACAO: Duration = Duration::from_secs(3);

/// A faixa 100.64.0.0/10 e a faixa CGNAT que o Tailscale usa para os
/// enderecos da tailnet. So conexoes dessa faixa podem comandar o app.
pub fn ip_na_faixa_tailscale(ip: &str) -> bool {
    let limpo = ip.trim().trim_matches(|c| c == '[' || c == ']');
    let limpo = limpo.split('%').next().unwrap_or(limpo);
    match limpo.parse::<std::net::IpAddr>() {
        Ok(std::net::IpAddr::V4(v4)) => {
            let o = v4.octets();
            // Forma canonica apenas: "100.100.1" nao e endereco de socket.
            limpo.split('.').count() == 4 && o[0] == 100 && (64..=127).contains(&o[1])
        }
        Ok(std::net::IpAddr::V6(v6)) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                let o = v4.octets();
                return o[0] == 100 && (64..=127).contains(&o[1]);
            }
            // fd7a:115c:a1e0::/48, a faixa IPv6 do Tailscale.
            let seg = v6.segments();
            seg[0] == 0xfd7a && seg[1] == 0x115c && seg[2] == 0xa1e0
        }
        Err(_) => false,
    }
}

/// URL sem userinfo e sem fragmento, com teto: o que volta ao
/// chamador nao carrega credencial nem token de fragmento.
pub fn limpar_url(url: &str) -> Option<String> {
    if url.len() > 2048 {
        return None;
    }
    let mut parsed = reqwest::Url::parse(url).ok()?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return None;
    }
    let _ = parsed.set_username("");
    let _ = parsed.set_password(None);
    parsed.set_fragment(None);
    let limpa = parsed.to_string();
    if limpa.len() > 2048 {
        None
    } else {
        Some(limpa)
    }
}

/// Colapsa espacos/quebras repetidas e corta no teto, marcando o corte.
pub fn filtrar_texto(bruto: &str, max_chars: usize) -> String {
    let mut saida = String::with_capacity(bruto.len().min(max_chars + 16));
    let mut ultimo_espaco = true; // evita espaco inicial
    let mut cortou = false;
    let mut contagem = 0usize;
    let mut caracteres = bruto.chars().peekable();
    while let Some(ch) = caracteres.next() {
        if ch.is_whitespace() {
            if !ultimo_espaco {
                saida.push(' ');
                contagem += 1;
                ultimo_espaco = true;
            }
        } else {
            saida.push(ch);
            contagem += 1;
            ultimo_espaco = false;
        }
        if contagem >= max_chars {
            // So marca corte se ainda resta conteudo de verdade.
            cortou = caracteres.any(|c| !c.is_whitespace());
            break;
        }
    }
    let mut texto = saida.trim_end().to_string();
    if cortou {
        texto.push_str(" [...]");
    }
    texto
}

/// Resolve um href contra a URL base de forma simples (absoluto,
/// relativo a raiz, relativo ao diretorio). Devolve None para
/// esquemas que nao interessam (javascript:, mailto:, #ancora...).
pub fn resolver_url(base: &str, href: &str) -> Option<String> {
    let href = href.trim();
    if href.is_empty() || href.starts_with('#') || href.len() > 2048 {
        return None;
    }
    let base_url = reqwest::Url::parse(base).ok()?;
    let resolvida = base_url.join(href).ok()?;
    limpar_url(resolvida.as_str())
}

/// Estimativa barata de complexidade antes do parse: conta tags e
/// profundidade de aninhamento numa varredura linear do HTML cru.
/// O parser (html5ever) nao tem prazo interruptivel; o teto aqui e
/// o que impede a entrada hostil de chegar nele.
pub fn complexidade_excessiva(html: &str) -> bool {
    let bytes = html.as_bytes();
    let mut tags = 0usize;
    let mut profundidade = 0usize;
    let mut i = 0usize;
    const VAZIAS: &[&str] = &[
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link",
        "meta", "param", "source", "track", "wbr",
    ];
    while i < bytes.len() {
        if bytes[i] != b'<' {
            i += 1;
            continue;
        }
        let Some(fim) = bytes[i..].iter().position(|&b| b == b'>') else {
            break;
        };
        let trecho = &html[i + 1..i + fim];
        i += fim + 1;
        let trecho = trecho.trim_start();
        if trecho.starts_with('!') || trecho.starts_with('?') {
            continue;
        }
        let fechamento = trecho.starts_with('/');
        let nome: String = trecho
            .trim_start_matches('/')
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric())
            .collect::<String>()
            .to_ascii_lowercase();
        if nome.is_empty() {
            continue;
        }
        tags += 1;
        if tags > MAX_NOS_HTML {
            return true;
        }
        if fechamento {
            profundidade = profundidade.saturating_sub(1);
        } else if !trecho.ends_with('/') && !VAZIAS.contains(&nome.as_str()) {
            profundidade += 1;
            if profundidade > MAX_PROFUNDIDADE_HTML {
                return true;
            }
        }
    }
    false
}

/// Elemento oculto nao entra na extracao: [hidden], aria-hidden,
/// display:none/visibility:hidden inline, template, ou ancestral
/// assim. Limite: oculto por classe externa nao da para saber sem
/// renderizar.
fn elemento_oculto(el: &scraper::ElementRef) -> bool {
    fn oculto(valor: &scraper::node::Element) -> bool {
        if valor.attr("hidden").is_some() {
            return true;
        }
        if valor
            .attr("aria-hidden")
            .map(|v| v.eq_ignore_ascii_case("true"))
            .unwrap_or(false)
        {
            return true;
        }
        if let Some(estilo) = valor.attr("style") {
            let compacto: String = estilo
                .chars()
                .filter(|c| !c.is_whitespace())
                .collect::<String>()
                .to_ascii_lowercase();
            if compacto.contains("display:none")
                || compacto.contains("visibility:hidden")
            {
                return true;
            }
        }
        false
    }
    if oculto(el.value()) {
        return true;
    }
    el.ancestors().any(|no| match no.value() {
        scraper::Node::Element(elemento) => {
            elemento.name() == "template" || oculto(elemento)
        }
        _ => false,
    })
}

/// Extrai titulo, texto visivel e links de um HTML ja baixado.
/// Devolve JSON compacto: {ok, modo, titulo, texto, links:[{t,u}]}.
/// HTML complexo demais devolve erro claro (erro_tipo "limite"),
/// nunca trava: o chamador sobe para o modo 2.
pub fn extrair_html(html: &str, url_base: &str, max_chars: usize) -> Value {
    if complexidade_excessiva(html) {
        return json!({"ok": false, "modo": 1, "erro_tipo": "limite",
                      "erro": "pagina complexa demais para o modo 1; subir para o modo 2"});
    }
    let inicio = std::time::Instant::now();
    let documento = Html::parse_document(html);
    // Teto de nos de verdade, antes dos seletores.
    if documento.tree.nodes().count() > MAX_NOS_HTML {
        return json!({"ok": false, "modo": 1, "erro_tipo": "limite",
                      "erro": "pagina complexa demais para o modo 1; subir para o modo 2"});
    }

    let titulo = Selector::parse("title")
        .ok()
        .and_then(|sel| documento.select(&sel).next())
        .map(|el| filtrar_texto(&el.text().collect::<String>(), 200))
        .unwrap_or_default();

    // Texto: prefere <main>/<article>; senao o body inteiro. Scripts,
    // estilos e navegacao repetida ficam fora pelo seletor de blocos.
    let mut texto_bruto = String::new();
    let seletor_blocos =
        Selector::parse("main p, main li, main h1, main h2, main h3, article p, article li, article h1, article h2, article h3")
            .expect("seletor fixo valido");
    let mut varridos = 0usize;
    for el in documento.select(&seletor_blocos) {
        varridos += 1;
        if varridos > 5_000
            || texto_bruto.len() > max_chars * 4 + 4_000
            || inicio.elapsed() > PRAZO_EXTRACAO
        {
            break;
        }
        if elemento_oculto(&el) {
            continue;
        }
        let trecho = el.text().collect::<String>();
        if trecho.trim().len() > 1 {
            texto_bruto.push_str(trecho.trim());
            texto_bruto.push('\n');
        }
    }
    if texto_bruto.trim().len() < 200 {
        texto_bruto.clear();
        let seletor_tudo = Selector::parse("body p, body li, body h1, body h2, body h3, body td")
            .expect("seletor fixo valido");
        varridos = 0;
        for el in documento.select(&seletor_tudo) {
            // Mesmo teto do ramo principal: pagina hostil com
            // milhoes de blocos nao enche a memoria.
            varridos += 1;
            if varridos > 5_000
                || texto_bruto.len() > max_chars * 4 + 4_000
                || inicio.elapsed() > PRAZO_EXTRACAO
            {
                break;
            }
            if elemento_oculto(&el) {
                continue;
            }
            let trecho = el.text().collect::<String>();
            if trecho.trim().len() > 1 {
                texto_bruto.push_str(trecho.trim());
                texto_bruto.push('\n');
            }
        }
    }
    let texto = filtrar_texto(&texto_bruto, max_chars);

    // Links com texto, sem duplicar URL, com teto.
    let mut links: Vec<Value> = Vec::new();
    let mut vistos: HashSet<String> = HashSet::new();
    if let Ok(sel) = Selector::parse("a[href]") {
        let mut varridos = 0usize;
        for el in documento.select(&sel) {
            // Teto de varredura e de vistos, nao so de devolvidos.
            varridos += 1;
            if links.len() >= MAX_LINKS
                || varridos > 2_000
                || vistos.len() > 2_000
                || inicio.elapsed() > PRAZO_EXTRACAO
            {
                break;
            }
            if elemento_oculto(&el) {
                continue;
            }
            let href = match el.value().attr("href") {
                Some(h) => h,
                None => continue,
            };
            let url = match resolver_url(url_base, href) {
                Some(u) => u,
                None => continue,
            };
            if !vistos.insert(url.clone()) {
                continue;
            }
            let rotulo = filtrar_texto(&el.text().collect::<String>(), 80);
            if rotulo.is_empty() {
                continue;
            }
            links.push(json!({"t": rotulo, "u": url}));
        }
    }

    json!({
        "ok": true,
        "modo": 1,
        "url": limpar_url(url_base).unwrap_or_default(),
        "titulo": titulo,
        "texto": texto,
        "links": links,
    })
}

/// IP privado/local/reservado nao pode ser alvo do modo 1: o celular
/// nao vira ponte para roteador, localhost ou outros aparelhos da
/// tailnet (SSRF). Vale para o host literal e para o que o DNS
/// resolver; redirects sao revalidados a cada salto.
pub fn ip_privado_ou_local(ip: &std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v4) => {
            let o = v4.octets();
            o[0] == 0 // 0.0.0.0/8 "esta rede"
                || v4.is_private()
                || v4.is_loopback()
                || v4.is_link_local()
                || v4.is_multicast()
                || v4.is_broadcast()
                || v4.is_unspecified()
                || v4.is_documentation()
                || (o[0] == 100 && (64..=127).contains(&o[1]))
                // 192.0.0.0/24 (IETF) e 192.0.2.0/24 (TEST-NET-1,
                // ja coberto por is_documentation); paridade Kotlin.
                || (o[0] == 192 && o[1] == 0 && (o[2] == 0 || o[2] == 2))
                || (o[0] == 192 && o[1] == 88 && o[2] == 99)
                || (o[0] == 198 && (18..=19).contains(&o[1]))
                || o[0] >= 240
        }
        std::net::IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                return ip_privado_ou_local(&std::net::IpAddr::V4(v4));
            }
            let seg = v6.segments();
            // Compativel ::a.b.c.d (ex.: ::127.0.0.1)
            if seg[..5].iter().all(|&g| g == 0) && seg[5] == 0 {
                let v4 = std::net::Ipv4Addr::new(
                    (seg[6] >> 8) as u8,
                    (seg[6] & 0xff) as u8,
                    (seg[7] >> 8) as u8,
                    (seg[7] & 0xff) as u8,
                );
                return ip_privado_ou_local(&std::net::IpAddr::V4(v4));
            }
            // NAT64 local-use 64:ff9b:1::/48: inteiro fora.
            if seg[0] == 0x0064 && seg[1] == 0xff9b && seg[2] == 1 {
                return true;
            }
            // NAT64 bem-conhecido 64:ff9b::/96 com IPv4 privado
            if seg[0] == 0x0064 && seg[1] == 0xff9b && seg[2] == 0 {
                let v4 = std::net::Ipv4Addr::new(
                    (seg[6] >> 8) as u8,
                    (seg[6] & 0xff) as u8,
                    (seg[7] >> 8) as u8,
                    (seg[7] & 0xff) as u8,
                );
                return ip_privado_ou_local(&std::net::IpAddr::V4(v4));
            }
            // 6to4 2002::/16 com IPv4 privado embutido
            if seg[0] == 0x2002 {
                let v4 = std::net::Ipv4Addr::new(
                    (seg[1] >> 8) as u8,
                    (seg[1] & 0xff) as u8,
                    (seg[2] >> 8) as u8,
                    (seg[2] & 0xff) as u8,
                );
                return ip_privado_ou_local(&std::net::IpAddr::V4(v4));
            }
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                || (seg[0] & 0xfe00) == 0xfc00
                || (seg[0] & 0xffc0) == 0xfe80
                || (seg[0] & 0xffc0) == 0xfec0 // site-local obsoleto
                || (seg[0] == 0x2001 && seg[1] == 0x0db8) // documentacao
                || (seg[0] == 0x2001 && seg[1] == 0x0002) // benchmarking
                || (seg[0] == 0x2001 && seg[1] == 0x0000) // Teredo 2001::/32
                || (seg[0] == 0x2001 && (seg[1] & 0xfff0) == 0x0020) // ORCHIDv2
                || seg[0] == 0x5f00 // SRv6 SIDs 5f00::/16
                || (seg[0] == 0x0100 && seg[1] == 0 && seg[2] == 0 && seg[3] == 0)
                || (seg[0] == 0xfd7a && seg[1] == 0x115c) // faixa IPv6 do Tailscale
        }
    }
}

/// Valida esquema/host da URL e resolve o DNS barrando IP privado.
/// Resta um TOCTOU classico (DNS mudar entre a checagem e a conexao);
/// a barreira principal e nao aceitar alvo interno conhecido.
pub fn url_publica_permitida(url: &str) -> Result<(), String> {
    let parsed = reqwest::Url::parse(url).map_err(|_| "URL invalida".to_string())?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return Err("esquema nao permitido".into());
    }
    // Ponto final nao muda o destino: localhost. e localhost.
    let host = parsed
        .host_str()
        .ok_or("URL sem host")?
        .to_ascii_lowercase()
        .trim_end_matches('.')
        .to_string();
    if host == "localhost"
        || host.ends_with(".localhost")
        || host.ends_with(".local")
        || host.ends_with(".internal")
        || host.ends_with(".home.arpa")
    {
        return Err("host local nao permitido".into());
    }
    if let Ok(ip) = host.trim_matches(|c| c == '[' || c == ']').parse::<std::net::IpAddr>() {
        if ip_privado_ou_local(&ip) {
            return Err("IP privado/local nao permitido".into());
        }
        return Ok(());
    }
    let porta = parsed.port_or_known_default().unwrap_or(443);
    // Cache curto por host: redirect em cadeia nao resolve o mesmo
    // host varias vezes. (Dedup entre threads fica no Kotlin; aqui
    // a cadeia de redirects e sequencial.)
    if let Some(publico) = cache_dns_consultar(&host) {
        return if publico {
            Ok(())
        } else {
            Err("host resolve para IP privado/local".into())
        };
    }
    // to_socket_addrs nao tem timeout: thread com teto de espera.
    // A espera tem teto (5 s), a thread nao: DNS travado fica
    // bloqueado no resolvedor alem do teto, e cada chamada nova
    // criava outra thread. Semaforo limita as resolucoes em voo;
    // sem vaga, recusa sem criar thread (a vaga volta quando a
    // resolucao termina, mesmo depois do timeout de quem esperou).
    let vaga = match VagaDns::adquirir() {
        Some(vaga) => vaga,
        None => return Err("host nao resolveu".into()),
    };
    let (tx, rx) = std::sync::mpsc::channel();
    let host_dns = host.clone();
    std::thread::spawn(move || {
        let _vaga = vaga;
        let resultado = std::net::ToSocketAddrs::to_socket_addrs(&(host_dns.as_str(), porta))
            .map(|iter| iter.collect::<Vec<_>>());
        let _ = tx.send(resultado);
    });
    match rx.recv_timeout(Duration::from_secs(5)) {
        Ok(Ok(enderecos)) => {
            if enderecos.is_empty() {
                return Err("host nao resolveu".into());
            }
            let publico = !enderecos.iter().any(|e| ip_privado_ou_local(&e.ip()));
            cache_dns_guardar(&host, publico);
            if !publico {
                return Err("host resolve para IP privado/local".into());
            }
            Ok(())
        }
        _ => Err("host nao resolveu".into()),
    }
}

fn cache_dns() -> &'static std::sync::Mutex<
    std::collections::HashMap<String, (std::time::Instant, bool)>,
> {
    static CACHE: std::sync::OnceLock<
        std::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, bool)>>,
    > = std::sync::OnceLock::new();
    CACHE.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()))
}

fn cache_dns_consultar(host: &str) -> Option<bool> {
    let cache = cache_dns().lock().ok()?;
    let (quando, publico) = cache.get(host)?;
    if quando.elapsed() < Duration::from_secs(60) {
        Some(*publico)
    } else {
        None
    }
}

fn cache_dns_guardar(host: &str, publico: bool) {
    if let Ok(mut cache) = cache_dns().lock() {
        // Poda o expirado antes de pensar em limpar tudo: entrada
        // vencida nao ocupa o teto nem forca clear do cache util.
        cache.retain(|_, (quando, _)| quando.elapsed() < Duration::from_secs(60));
        if cache.len() > 256 {
            cache.clear();
        }
        cache.insert(host.to_string(), (std::time::Instant::now(), publico));
    }
}

/// Teto de resolucoes DNS simultaneas no nucleo. A thread de
/// resolucao pode ficar bloqueada no resolvedor do sistema alem
/// do timeout de espera de quem chamou; sem teto, host que nao
/// resolve acumula thread a cada tentativa.
const MAX_RESOLUCOES_DNS: usize = 4;

struct VagaDns(&'static std::sync::atomic::AtomicUsize);

impl VagaDns {
    fn adquirir() -> Option<VagaDns> {
        Self::adquirir_em(&contador_dns())
    }

    fn adquirir_em(
        contador: &'static std::sync::atomic::AtomicUsize,
    ) -> Option<VagaDns> {
        use std::sync::atomic::Ordering;
        let mut atual = contador.load(Ordering::SeqCst);
        loop {
            if atual >= MAX_RESOLUCOES_DNS {
                return None;
            }
            match contador.compare_exchange_weak(
                atual,
                atual + 1,
                Ordering::SeqCst,
                Ordering::SeqCst,
            ) {
                Ok(_) => return Some(VagaDns(contador)),
                Err(visto) => atual = visto,
            }
        }
    }
}

impl Drop for VagaDns {
    fn drop(&mut self) {
        self.0.fetch_sub(1, std::sync::atomic::Ordering::SeqCst);
    }
}

fn contador_dns() -> &'static std::sync::atomic::AtomicUsize {
    static CONTADOR: std::sync::atomic::AtomicUsize =
        std::sync::atomic::AtomicUsize::new(0);
    &CONTADOR
}

/// Decisao sobre um redirect do modo 1. Bloqueio de seguranca
/// (downgrade, IP privado, esquema) devolve erro_tipo "bloqueio"
/// para o chamador NAO escalar para o modo 2.
#[derive(Debug, PartialEq)]
pub enum DecisaoRedirect {
    Seguir,
    Bloqueio(&'static str),
    Demais,
}

pub fn decisao_redirect(
    esquema_anterior: Option<&str>,
    url_destino: &str,
    saltos_anteriores: usize,
) -> DecisaoRedirect {
    if saltos_anteriores >= 5 {
        return DecisaoRedirect::Demais;
    }
    let esquema_destino = url_destino.split(':').next().unwrap_or("");
    if esquema_anterior == Some("https") && esquema_destino == "http" {
        return DecisaoRedirect::Bloqueio("redirect rebaixa https para http");
    }
    if url_publica_permitida(url_destino).is_err() {
        return DecisaoRedirect::Bloqueio("redirect para alvo nao permitido");
    }
    DecisaoRedirect::Seguir
}

/// Modo 1 completo: baixa a URL (HTTPS com rustls, sem cookies — o
/// perfil com login vive no WebView, modos 2/3) e extrai.
pub fn buscar_e_extrair(url: &str, max_chars: usize) -> Value {
    if let Err(motivo) = url_publica_permitida(url) {
        return json!({"ok": false, "modo": 1, "erro_tipo": "bloqueio",
                      "erro": format!("bloqueado: {motivo}")});
    }
    // A politica de redirect marca se a recusa foi bloqueio de
    // seguranca: o erro final carrega erro_tipo "bloqueio" e o
    // chamador nao escala para o modo 2.
    let bloqueio_redirect = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    let marca_bloqueio = bloqueio_redirect.clone();
    let cliente = match reqwest::blocking::Client::builder()
        .timeout(Duration::from_secs(20))
        .redirect(reqwest::redirect::Policy::custom(move |tentativa| {
            let anterior = tentativa
                .previous()
                .last()
                .map(|u| u.scheme().to_string());
            match decisao_redirect(
                anterior.as_deref(),
                tentativa.url().as_str(),
                tentativa.previous().len(),
            ) {
                DecisaoRedirect::Seguir => tentativa.follow(),
                DecisaoRedirect::Bloqueio(motivo) => {
                    marca_bloqueio.store(true, std::sync::atomic::Ordering::SeqCst);
                    tentativa.error(motivo)
                }
                DecisaoRedirect::Demais => tentativa.error("redirects demais"),
            }
        }))
        .user_agent("Mozilla/5.0 (Linux; Android 14; SM-S908E) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36 NavegadorGinga/0.2.5")
        .build()
    {
        Ok(c) => c,
        Err(_) => return json!({"ok": false, "modo": 1, "erro": "falha interna do nucleo"}),
    };
    // Userinfo/fragmento nao vao na requisicao nem voltam na resposta.
    let url_limpa = limpar_url(url).unwrap_or_else(|| url.to_string());
    let resposta = match cliente.get(&url_limpa).send() {
        Ok(r) => r,
        Err(_) => {
            // Generico: o erro do reqwest carrega a URL inteira.
            // Bloqueio de redirect nao escala para o modo 2.
            if bloqueio_redirect.load(std::sync::atomic::Ordering::SeqCst) {
                return json!({"ok": false, "modo": 1, "erro_tipo": "bloqueio",
                              "erro": "bloqueado: redirect para alvo nao permitido"});
            }
            return json!({"ok": false, "modo": 1, "erro": "falha de rede no modo 1"});
        }
    };
    let status = resposta.status().as_u16();
    let url_final = limpar_url(resposta.url().as_str()).unwrap_or_default();
    let tipo = resposta
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_ascii_lowercase();
    if !tipo.contains("html") && !tipo.contains("text") && !tipo.is_empty() {
        return json!({"ok": false, "modo": 1, "status": status,
                      "erro": "conteudo nao e HTML; subir para o modo 2"});
    }
    use std::io::Read;
    let mut bytes: Vec<u8> = Vec::new();
    let mut leitor = resposta.take((MAX_BYTES + 1) as u64);
    if leitor.read_to_end(&mut bytes).is_err() {
        return json!({"ok": false, "modo": 1, "erro": "falha de leitura no modo 1"});
    }
    if bytes.len() > MAX_BYTES {
        return json!({"ok": false, "modo": 1, "status": status,
                      "erro": "pagina grande demais para o modo 1; subir para o modo 2"});
    }
    let html = String::from_utf8_lossy(&bytes);
    let mut resultado = extrair_html(&html, &url_final, max_chars);
    resultado["status"] = json!(status);
    // Texto vazio ou quase: provavelmente nasce via JavaScript.
    let texto_len = resultado["texto"].as_str().map(|t| t.len()).unwrap_or(0);
    if texto_len < 120 && resultado["erro_tipo"].as_str() != Some("limite") {
        resultado["ok"] = json!(false);
        resultado["erro"] = json!("pouco texto sem JavaScript; subir para o modo 2");
    }
    resultado
}

/// Ponto de entrada simples para o JNI e para testes: JSON em, JSON fora.
/// Entrada: {"url": "...", "max": 6000}
pub fn extrair_json(entrada: &str) -> String {
    let pedido: Value = serde_json::from_str(entrada).unwrap_or_else(|_| json!({}));
    let url = pedido["url"].as_str().unwrap_or("");
    let max = pedido["max"]
        .as_u64()
        .map(|v| v as usize)
        .unwrap_or(MAX_TEXT_PADRAO)
        .clamp(200, 30_000);
    if !(url.starts_with("http://") || url.starts_with("https://")) {
        return json!({"ok": false, "modo": 1, "erro": "URL invalida"}).to_string();
    }
    buscar_e_extrair(url, max).to_string()
}

#[cfg(feature = "android")]
mod jni_bridge {
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;

    /// Java_br_dev_navegadorginga_Core_nativeExtrair
    /// get_string/new_string tambem dentro do catch_unwind: panic
    /// em qualquer ponto da ponte nao atravessa o JNI.
    #[no_mangle]
    pub extern "system" fn Java_br_dev_navegadorginga_Core_nativeExtrair(
        mut env: JNIEnv,
        _classe: JClass,
        entrada: JString,
    ) -> jstring {
        let resultado = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let pedido: String = env
                .get_string(&entrada)
                .map(|s| s.into())
                .unwrap_or_default();
            let resposta = super::extrair_json(&pedido);
            match env.new_string(resposta) {
                Ok(s) => s.into_raw(),
                Err(_) => std::ptr::null_mut(),
            }
        }));
        resultado.unwrap_or(std::ptr::null_mut())
    }

    /// Java_br_dev_navegadorginga_Core_nativeIpTailscale
    #[no_mangle]
    pub extern "system" fn Java_br_dev_navegadorginga_Core_nativeIpTailscale(
        mut env: JNIEnv,
        _classe: JClass,
        ip: JString,
    ) -> bool {
        // Panic nao atravessa JNI: fora da faixa em caso de falha.
        std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let ip: String = env.get_string(&ip).map(|s| s.into()).unwrap_or_default();
            super::ip_na_faixa_tailscale(&ip)
        }))
        .unwrap_or(false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn faixa_tailscale_aceita_100_64_a_100_127() {
        assert!(ip_na_faixa_tailscale("100.64.0.1"));
        assert!(ip_na_faixa_tailscale("100.100.5.9"));
        assert!(ip_na_faixa_tailscale("100.127.255.254"));
    }

    #[test]
    fn faixa_tailscale_recusa_fora_e_invalido() {
        assert!(!ip_na_faixa_tailscale("100.63.0.1"));
        assert!(!ip_na_faixa_tailscale("100.128.0.1"));
        assert!(!ip_na_faixa_tailscale("192.168.0.10"));
        assert!(!ip_na_faixa_tailscale("10.0.0.5"));
        assert!(!ip_na_faixa_tailscale("8.8.8.8"));
        assert!(!ip_na_faixa_tailscale("100.100.1"));
        assert!(!ip_na_faixa_tailscale("100.100.1.999"));
        assert!(!ip_na_faixa_tailscale("abc"));
        assert!(!ip_na_faixa_tailscale(""));
    }

    #[test]
    fn filtro_colapsa_espacos_e_corta() {
        assert_eq!(filtrar_texto("  a \n\n  b\t c ", 100), "a b c");
        let longo = "x ".repeat(500);
        let cortado = filtrar_texto(&longo, 50);
        assert!(cortado.ends_with("[...]"));
        assert!(cortado.chars().count() <= 56);
    }

    #[test]
    fn resolver_url_cobre_relativos_e_recusa_esquemas() {
        let base = "https://exemplo.com/blog/post.html";
        assert_eq!(
            resolver_url(base, "/sobre").as_deref(),
            Some("https://exemplo.com/sobre")
        );
        assert_eq!(
            resolver_url(base, "outro.html").as_deref(),
            Some("https://exemplo.com/blog/outro.html")
        );
        assert_eq!(
            resolver_url(base, "//cdn.exemplo.com/a.js").as_deref(),
            Some("https://cdn.exemplo.com/a.js")
        );
        assert_eq!(
            resolver_url(base, "https://outro.com/x").as_deref(),
            Some("https://outro.com/x")
        );
        assert_eq!(resolver_url(base, "javascript:void(0)"), None);
        assert_eq!(resolver_url(base, "mailto:a@b.com"), None);
        assert_eq!(resolver_url(base, "#topo"), None);
    }

    #[test]
    fn extrair_html_titulo_texto_e_links_sem_duplicar() {
        let html = r#"<html><head><title>Pagina Teste</title>
            <script>var segredo = 1;</script></head>
            <body><nav><a href="/menu">Menu</a></nav>
            <main><h1>Manchete</h1>
            <p>Primeiro paragrafo com conteudo de verdade para ler.</p>
            <p>Segundo paragrafo tambem com conteudo suficiente aqui.</p>
            <p>Terceiro paragrafo para passar do minimo de texto util.</p>
            <a href="/alvo">Abrir alvo</a>
            <a href="/alvo">Abrir alvo de novo</a>
            <a href="javascript:void(0)">Nao entra</a>
            </main></body></html>"#;
        let r = extrair_html(html, "https://exemplo.com/pagina", 6_000);
        assert_eq!(r["ok"], true);
        assert_eq!(r["titulo"], "Pagina Teste");
        let texto = r["texto"].as_str().unwrap();
        assert!(texto.contains("Manchete"));
        assert!(texto.contains("Primeiro paragrafo"));
        assert!(!texto.contains("segredo"));
        let links = r["links"].as_array().unwrap();
        let urls: Vec<&str> = links.iter().filter_map(|l| l["u"].as_str()).collect();
        assert!(urls.contains(&"https://exemplo.com/alvo"));
        assert_eq!(urls.iter().filter(|u| **u == "https://exemplo.com/alvo").count(), 1);
    }

    #[test]
    fn ssrf_bloqueia_privado_local_e_tailnet() {
        for url in [
            "http://127.0.0.1/admin",
            "http://192.168.0.1/",
            "http://10.0.0.5/",
            "http://100.100.1.2:8770/cmd",
            "http://[::1]/",
            "http://[fd7a:115c:a1e0::1]/",
            "https://localhost/x",
            "https://roteador.local/",
            "file:///etc/passwd",
        ] {
            assert!(url_publica_permitida(url).is_err(), "{url}");
        }
        assert!(url_publica_permitida("https://8.8.8.8/").is_ok());
        assert!(ip_na_faixa_tailscale("::ffff:100.100.1.2"));
    }

    #[test]
    fn faixa_tailscale_ipv6_e_mapeado_hex() {
        assert!(ip_na_faixa_tailscale("fd7a:115c:a1e0::1"));
        assert!(ip_na_faixa_tailscale("fd7a:115c:a1e0:ab12::5"));
        assert!(!ip_na_faixa_tailscale("fd7a:115c:a1e1::1"));
        assert!(!ip_na_faixa_tailscale("fd00::1"));
        assert!(ip_na_faixa_tailscale("::ffff:6440:1")); // 100.64.0.1
        assert!(!ip_na_faixa_tailscale("100.100.1"));
    }

    #[test]
    fn ssrf_formas_nao_canonicas_e_ipv6() {
        for url in [
            "http://2130706433/admin",
            "http://0x7f000001/admin",
            "http://0177.0.0.1/admin",
            "http://127.1/admin",
            "https://localhost./x",
            "https://roteador.local./",
            "http://[0:0:0:0:0:0:0:1]/",
            "http://[::ffff:7f00:1]/",
            "http://[::127.0.0.1]/",
            "http://[64:ff9b::a9fe:a9fe]/", // NAT64 -> 169.254.169.254
            "http://[2001:db8::1]/",
            "http://0.0.0.1/",
        ] {
            assert!(url_publica_permitida(url).is_err(), "{url}");
        }
    }

    #[test]
    fn limpar_url_tira_userinfo_fragmento_e_teto() {
        assert_eq!(
            limpar_url("https://usuario:senha@exemplo.com/p?x=1#token").as_deref(),
            Some("https://exemplo.com/p?x=1")
        );
        assert_eq!(limpar_url("javascript:alert(1)"), None);
        let longa = format!("https://exemplo.com/{}", "a".repeat(3000));
        assert_eq!(limpar_url(&longa), None);
        assert_eq!(
            resolver_url("https://exemplo.com/a", "https://u:p@outro.com/b#frag").as_deref(),
            Some("https://outro.com/b")
        );
    }

    #[test]
    fn extrair_html_url_e_links_limpos_e_tetos() {
        let mut html = String::from("<html><head><title>T</title></head><body><main>");
        for i in 0..300 {
            html.push_str(&format!("<p>paragrafo numero {i} com texto suficiente</p>"));
            html.push_str(&format!("<a href=\"/p{i}#frag\">link {i}</a>"));
        }
        html.push_str("</main></body></html>");
        let r = extrair_html(&html, "https://u:p@exemplo.com/pagina#segredo", 500);
        assert_eq!(r["url"], "https://exemplo.com/pagina");
        let links = r["links"].as_array().unwrap();
        assert!(links.len() <= MAX_LINKS);
        for link in links {
            let u = link["u"].as_str().unwrap();
            assert!(!u.contains('#') && !u.contains('@'), "{u}");
            assert!(u.len() <= 2048);
        }
        assert!(r["texto"].as_str().unwrap().chars().count() <= 520);
    }

    #[test]
    fn extrair_json_recusa_url_invalida_sem_rede() {
        let r: Value = serde_json::from_str(&extrair_json(r#"{"url":"ftp://x"}"#)).unwrap();
        assert_eq!(r["ok"], false);
    }
    #[test]
    fn redirect_bloqueado_e_bloqueio_nao_escala() {
        // Downgrade, IP privado e esquema estranho: bloqueio.
        assert!(matches!(
            decisao_redirect(Some("https"), "http://8.8.8.8/", 1),
            DecisaoRedirect::Bloqueio(_)
        ));
        assert!(matches!(
            decisao_redirect(Some("https"), "https://192.168.0.1/", 1),
            DecisaoRedirect::Bloqueio(_)
        ));
        assert!(matches!(
            decisao_redirect(Some("https"), "file:///etc/passwd", 1),
            DecisaoRedirect::Bloqueio(_)
        ));
        assert_eq!(
            decisao_redirect(Some("https"), "https://8.8.8.8/", 1),
            DecisaoRedirect::Seguir
        );
        assert_eq!(
            decisao_redirect(Some("https"), "https://8.8.8.8/", 5),
            DecisaoRedirect::Demais
        );
    }

    #[test]
    fn faixas_ip_paridade_e_especiais() {
        for url in [
            "http://192.0.0.1/",
            "http://192.0.2.1/",
            "http://192.88.99.1/",
            "http://[64:ff9b:1::808:808]/", // NAT64 local-use, IPv4 publico
            "http://[2001::1]/",            // Teredo
            "http://[2001:20::1]/",         // ORCHIDv2
            "http://[5f00::1]/",            // SRv6
        ] {
            assert!(url_publica_permitida(url).is_err(), "{url}");
        }
        // 192.0.1.x e publico; NAT64 bem-conhecido com IPv4 publico idem.
        assert!(url_publica_permitida("http://192.0.1.1/").is_ok());
        assert!(url_publica_permitida("http://[64:ff9b::808:808]/").is_ok());
    }

    #[test]
    fn html_hostil_aninhado_erro_claro_sem_travar() {
        let inicio = std::time::Instant::now();
        let html = format!(
            "<html><body>{}texto{}</body></html>",
            "<li>".repeat(30_000),
            "</li>".repeat(30_000)
        );
        let r = extrair_html(&html, "https://exemplo.com/", 6_000);
        assert_eq!(r["ok"], false);
        assert_eq!(r["erro_tipo"], "limite");
        assert!(inicio.elapsed() < Duration::from_secs(5), "{:?}", inicio.elapsed());
        // Muitos nos rasos tambem batem no teto.
        let raso = format!("<html><body>{}</body></html>", "<p>x</p>".repeat(70_000));
        assert!(complexidade_excessiva(&raso));
    }

    #[test]
    fn vaga_dns_tem_teto_e_nao_estoura() {
        // Contador proprio (vazado de proposito para ser 'static):
        // prova teto e devolucao sem criar thread nem resolver
        // nome nenhum, e sem mexer no contador global.
        let contador: &'static std::sync::atomic::AtomicUsize =
            Box::leak(Box::new(std::sync::atomic::AtomicUsize::new(0)));
        let mut vagas = Vec::new();
        for _ in 0..MAX_RESOLUCOES_DNS {
            vagas.push(VagaDns::adquirir_em(&contador).expect("vaga livre"));
        }
        assert_eq!(
            contador.load(std::sync::atomic::Ordering::SeqCst),
            MAX_RESOLUCOES_DNS
        );
        // Alem do teto: recusa, sem incrementar.
        assert!(VagaDns::adquirir_em(&contador).is_none());
        assert_eq!(
            contador.load(std::sync::atomic::Ordering::SeqCst),
            MAX_RESOLUCOES_DNS
        );
        // Soltar uma vaga devolve o lugar: da para adquirir de novo.
        vagas.pop();
        assert_eq!(
            contador.load(std::sync::atomic::Ordering::SeqCst),
            MAX_RESOLUCOES_DNS - 1
        );
        assert!(VagaDns::adquirir_em(contador).is_some());
    }

    #[test]
    fn conteudo_oculto_fora_da_extracao() {
        let html = r#"<html><head><title>T</title></head><body><main>
            <p>Paragrafo visivel com conteudo de verdade para ler aqui.</p>
            <p hidden>segredo hidden</p>
            <div style="display:none"><p>segredo display</p></div>
            <div aria-hidden="true"><p>segredo aria</p></div>
            <template><p>segredo template</p></template>
            <p style="visibility: hidden">segredo visibility</p>
            <a href="/visivel">link visivel</a>
            <a href="/oculto" style="display:none">link oculto</a>
            </main></body></html>"#;
        let r = extrair_html(html, "https://exemplo.com/", 6_000);
        let texto = r["texto"].as_str().unwrap();
        assert!(texto.contains("visivel com conteudo"), "{texto}");
        assert!(!texto.contains("segredo"), "{texto}");
        let urls: Vec<&str> = r["links"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|l| l["u"].as_str())
            .collect();
        assert!(urls.contains(&"https://exemplo.com/visivel"));
        assert!(!urls.contains(&"https://exemplo.com/oculto"));
    }
}
