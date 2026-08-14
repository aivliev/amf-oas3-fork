package amf.cli.internal.commands

import amf.aml.client.scala.AMLConfiguration
import amf.aml.internal.utils.VocabulariesRegister
import amf.apicontract.client.scala.{AsyncAPIConfiguration, OASConfiguration, RAMLConfiguration}
import amf.apicontract.internal.convert.ApiRegister
import amf.core.client.common.transform._
import amf.core.client.scala.AMFGraphConfiguration
import amf.core.client.scala.config.RenderOptions
import amf.core.client.scala.model.document.BaseUnit
import amf.core.internal.parser.{AMFCompiler, CompilerConfiguration}
import amf.core.internal.remote.{Cache, Context, Platform, Spec}

import java.io.BufferedInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.{Files, Path, Paths, SimpleFileVisitor, StandardCopyOption}
import java.util.zip.ZipInputStream
import scala.concurrent.{ExecutionContext, Future}
import scala.util.matching.Regex
import org.json.{JSONArray, JSONObject}
import java.util.{ArrayList, LinkedHashMap}

trait CommandHelper {
  val platform: Platform

  def AMFInit(configuration: AMFGraphConfiguration): Future[Unit] = {
    implicit val context: ExecutionContext = configuration.getExecutionContext
    ApiRegister.register(platform)
    VocabulariesRegister.register(platform) // validation dialect was not being parsed by static config.
    Future.successful {}
  }

  def ensureUrl(inputFile: String): String =
    if (inputFile.startsWith("file:") || inputFile.startsWith("http:") || inputFile.startsWith("https:")) inputFile
    else if (inputFile.startsWith("/")) s"file://$inputFile"
    else s"file://$inputFile"

  private val mainInExchangeRegex: Regex = """"main"\s*:\s*"([^"]+)"""".r

  private def asLocalPath(resource: String): Option[Path] = {
    if (resource.startsWith("http:") || resource.startsWith("https:")) None
    else if (resource.startsWith("file:")) {
      Some(Paths.get(java.net.URI.create(resource)))
    } else {
      Some(Paths.get(resource))
    }
  }

  private def deleteDirectory(path: Path): Unit = {
    if (Files.exists(path)) {
      Files.walkFileTree(path, new SimpleFileVisitor[Path]() {
        override def visitFile(file: Path, attrs: BasicFileAttributes): java.nio.file.FileVisitResult = {
          Files.delete(file)
          java.nio.file.FileVisitResult.CONTINUE
        }
        override def postVisitDirectory(dir: Path, exc: java.io.IOException): java.nio.file.FileVisitResult = {
          Files.delete(dir)
          java.nio.file.FileVisitResult.CONTINUE
        }
      })
    }
  }

  private def unzipTo(sourceZip: Path, targetDir: Path): Unit = {
    Files.createDirectories(targetDir)
    val input = new ZipInputStream(new BufferedInputStream(Files.newInputStream(sourceZip)))
    try {
      Iterator
        .continually(input.getNextEntry)
        .takeWhile(_ != null)
        .foreach { entry =>
          val resolved = targetDir.resolve(entry.getName).normalize()
          if (!resolved.startsWith(targetDir)) {
            throw new IllegalArgumentException(s"Zip entry points outside target dir: ${entry.getName}")
          }
          if (entry.isDirectory) {
            Files.createDirectories(resolved)
          } else {
            Option(resolved.getParent).foreach(parent => Files.createDirectories(parent))
            Files.copy(input, resolved, StandardCopyOption.REPLACE_EXISTING)
          }
        }
    } finally input.close()
  }

  private def detectMainRaml(extractedDir: Path): Path = {
    val exchange = extractedDir.resolve("exchange.json")
    if (Files.exists(exchange)) {
      val content = new String(Files.readAllBytes(exchange), StandardCharsets.UTF_8)
      mainInExchangeRegex.findFirstMatchIn(content).map(_.group(1)).foreach { main =>
        val candidate = extractedDir.resolve(main).normalize()
        if (candidate.startsWith(extractedDir) && Files.exists(candidate)) return candidate
      }
    }

    val stream = Files.walk(extractedDir)
    try {
      stream
        .filter(path => Files.isRegularFile(path) && path.getFileName.toString.toLowerCase.endsWith(".raml"))
        .findFirst()
        .orElseThrow(() => new IllegalArgumentException("No .raml file found in extracted ZIP input"))
    } finally stream.close()
  }

  protected def effectiveInputLocation(input: String): String = {
    val maybePath = asLocalPath(input)
    maybePath match {
      case Some(localPath)
          if Files.exists(localPath) && Files.isRegularFile(localPath) && localPath.getFileName.toString.toLowerCase
            .endsWith(".zip") =>
        val zipName      = localPath.getFileName.toString.stripSuffix(".zip")
        val zipParentDir = Option(localPath.getParent).getOrElse(Paths.get(".")).toAbsolutePath.normalize()
        val extractedTo  = zipParentDir.resolve(".amf-cli-unpacked").resolve(zipName)
        deleteDirectory(extractedTo)
        unzipTo(localPath, extractedTo)
        ensureUrl(detectMainRaml(extractedTo).toAbsolutePath.toString)
      case _ =>
        ensureUrl(input)
    }
  }

  protected def processDialects(config: ParserConfig, configuration: AMLConfiguration): Future[AMLConfiguration] = {
    implicit val context: ExecutionContext = configuration.getExecutionContext
    val dialectFutures = config.dialects.map(dialect => configuration.baseUnitClient().parseDialect(dialect))
    Future.sequence(dialectFutures) map (results =>
      results.foldLeft(configuration) { case (conf, result) =>
        conf.withDialect(result.dialect)
      }
    )
  }

  protected def parseInput(
      config: ParserConfig,
      configuration: AMFGraphConfiguration
  ): Future[(BaseUnit, Spec, String)] = {
    implicit val context: ExecutionContext = configuration.getExecutionContext
    val inputFile                          = effectiveInputLocation(config.input.get)
    val configClient                       = configuration.baseUnitClient()
    val parseResult                        = configClient.parse(inputFile)
    parseResult.map(result => (result.baseUnit, result.sourceSpec, inputFile))
  }

  protected def resolve(
      config: ParserConfig,
      unit: BaseUnit,
      specId: Spec,
      inputFile: String,
      configuration: AMFGraphConfiguration
  ): Future[BaseUnit] = {
    implicit val context: ExecutionContext = configuration.getExecutionContext
    val configClient                       = configFor(specId).getOrElse(configuration).baseUnitClient()
    if (config.resolve && config.validate) {
      val parsed = AMFCompiler(
        inputFile,
        Context(platform),
        cache = Cache(),
        CompilerConfiguration(configuration)
      ).build()
      parsed map { parsed =>
        configClient.transform(parsed, PipelineId.Default).baseUnit
      }
    } else if (config.resolve) {
      Future {
        configClient.transform(unit, PipelineId.Default).baseUnit
      }
    } else {
      Future { unit }
    }
  }

  private def normalizeRenderedOas(spec: Spec, rendered: String): String = spec match {
    case Spec.OAS30 | Spec.OAS31 =>
      val normalized = normalizeJson(new JSONObject(rendered), spec == Spec.OAS30).asInstanceOf[JSONObject]
      normalized.toString(2)
    case _ => rendered
  }

  protected def renderOutput(spec: Spec, rendered: String, outputMediaType: Option[String]): String = {
    val normalized = normalizeRenderedOas(spec, rendered)
    outputMediaType match {
      case Some(mt) if mt == "application/yaml" => jsonToYaml(normalized)
      case _                                   => normalized
    }
  }

  private def normalizeJson(value: Any, oas30: Boolean): Any = value match {
    case obj: JSONObject =>
      if (obj.has("content") && obj.get("content").isInstanceOf[JSONObject]) {
        val content = obj.getJSONObject("content")
        content.keySet().toArray(Array.empty[String]).toSeq.foreach { mediaKey =>
          content.get(mediaKey) match {
            case mediaObj: JSONObject => hoistExamples(mediaObj, oas30)
            case _                    => // ignore
          }
        }
      }

      if (obj.has("parameters") && obj.get("parameters").isInstanceOf[JSONArray]) {
        val params = obj.getJSONArray("parameters")
        var idx    = 0
        while (idx < params.length()) {
          params.get(idx) match {
            case paramObj: JSONObject => hoistExamples(paramObj, oas30)
            case _                    => // ignore
          }
          idx += 1
        }
      }

      if (obj.has("headers") && obj.get("headers").isInstanceOf[JSONObject]) {
        val headers = obj.getJSONObject("headers")
        headers.keySet().toArray(Array.empty[String]).toSeq.foreach { headerKey =>
          headers.get(headerKey) match {
            case headerObj: JSONObject => hoistExamples(headerObj, oas30)
            case _                     => // ignore
          }
        }
      }

      val keys = obj.keySet().toArray(Array.empty[String]).toSeq
      keys.foreach { key =>
        if (key != "content" && key != "parameters" && key != "headers") {
          val current = obj.get(key)
          obj.put(key, normalizeJson(current, oas30))
        }
      }

      if (obj.has("x-amf-examples")) {
        val examples = obj.remove("x-amf-examples").asInstanceOf[JSONObject]
        val values   = examples.keySet().toArray(Array.empty[String]).toSeq.map(k => unwrapExampleValue(examples.get(k)))
        if (oas30) {
          if (values.nonEmpty) obj.put("example", values.head)
        } else {
          obj.put("examples", valuesAsArray(values))
        }
      }

      if (!oas30 && obj.has("example")) {
        obj.put("examples", valuesAsArray(Seq(unwrapExampleValue(obj.remove("example")))))
      }

      if (obj.has("x-tags")) {
        val tags = obj.remove("x-tags")
        obj.put("tags", tags)
      }

      obj.remove("consumes")
      obj.remove("produces")
      obj.remove("schemes")
      obj
    case arr: JSONArray =>
      var idx = 0
      while (idx < arr.length()) {
        arr.put(idx, normalizeJson(arr.get(idx), oas30))
        idx += 1
      }
      arr
    case other => other
  }

  private def hoistExamples(container: JSONObject, oas30: Boolean): JSONObject = {
    if (container.has("schema") && container.get("schema").isInstanceOf[JSONObject]) {
      val schema = container.getJSONObject("schema")
      if (schema.has("x-amf-examples")) {
        val examples = schema.remove("x-amf-examples").asInstanceOf[JSONObject]
        val named = new JSONObject()
        examples.keySet().toArray(Array.empty[String]).toSeq.foreach { name =>
          named.put(name, new JSONObject().put("value", unwrapExampleValue(examples.get(name))))
        }
        container.put("examples", named)
      }
      container.put("schema", normalizeJson(schema, oas30))
    }
    container
  }

  private def valuesAsArray(values: Seq[Any]): JSONArray = {
    val array = new JSONArray()
    values.foreach(array.put(_))
    array
  }

  private def jsonToYaml(json: String): String = {
    val mapperClass = Class.forName("com.fasterxml.jackson.dataformat.yaml.YAMLMapper")
    val mapper      = mapperClass.getDeclaredConstructor().newInstance()
    val javaValue   = toJavaStructure(new JSONObject(json)).asInstanceOf[Object]
    mapperClass.getMethod("writeValueAsString", classOf[Object]).invoke(mapper, javaValue).asInstanceOf[String]
  }

  private def toJavaStructure(value: Any): Any = value match {
    case obj: JSONObject =>
      val map = new LinkedHashMap[String, Any]()
      obj.keySet().toArray(Array.empty[String]).toSeq.foreach { key =>
        map.put(key, toJavaStructure(obj.get(key)))
      }
      map
    case arr: JSONArray =>
      val list = new ArrayList[Any]()
      var idx  = 0
      while (idx < arr.length()) {
        list.add(toJavaStructure(arr.get(idx)))
        idx += 1
      }
      list
    case other => other
  }

  private def unwrapExampleValue(example: Any): Any = example match {
    case obj: JSONObject if obj.length() == 1 && obj.has("value") => obj.get("value")
    case other                                                    => other
  }

  protected def generateOutput(
      config: ParserConfig,
      unit: BaseUnit,
      configuration: AMFGraphConfiguration
  ): Future[Unit] = {
    implicit val context: ExecutionContext = configuration.getExecutionContext
    var generateOptions                    = RenderOptions()
    if (config.withSourceMaps) {
      generateOptions = generateOptions.withSourceMaps
    }
    if (config.withSourceInformation) {
      generateOptions = generateOptions.withSourceInformation
    }
    if (config.withCompactNamespaces) {
      generateOptions = generateOptions.withCompactUris
    }
    val spec         = effectiveVendor(config.outputFormat)
    val renderConfig = configFor(spec)
    val rendered =
      renderConfig
        .getOrElse(AMFGraphConfiguration.predefined())
        .withRenderOptions(generateOptions)
        .baseUnitClient()
        .render(unit)
    val normalized = renderOutput(spec, rendered, config.outputMediaType)
    config.output match {
      case Some(f) =>
        platform.write(ensureUrl(f), normalized)
      case None =>
        Future.successful(config.stdout.print(normalized))
    }
  }

  def effectiveMediaType(mediaType: Option[String], spec: Option[String]): String = {
    mediaType match {
      case Some(effectiveMediaType) => effectiveMediaType
      case None                     => "*/*"
    }
  }

  private def configFor(spec: Spec): Option[AMFGraphConfiguration] = spec match {
    case Spec.RAML10 => Some(RAMLConfiguration.RAML10())
    case Spec.RAML08 => Some(RAMLConfiguration.RAML08())
    case Spec.OAS20  => Some(OASConfiguration.OAS20())
    case Spec.OAS30  => Some(OASConfiguration.OAS30())
    case Spec.OAS31  => Some(OASConfiguration.OAS31())
    case Spec.ASYNC20 | Spec.ASYNC21 | Spec.ASYNC22 | Spec.ASYNC23 | Spec.ASYNC24 | Spec.ASYNC25 | Spec.ASYNC26 =>
      Some(AsyncAPIConfiguration.Async20())
    case _ => None
  }

  def effectiveVendor(spec: Option[String]): Spec = spec.flatMap(Spec.unapply).getOrElse(Spec("unknown"))

}
