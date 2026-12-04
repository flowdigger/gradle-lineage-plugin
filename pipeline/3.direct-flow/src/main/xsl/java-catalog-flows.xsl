<?xml version="1.0" encoding="UTF-8"?>
<!--
  Catalog-driven Java flow derivation (ADR-0016): entries, passthroughs, SQL carriers,
  routine calls, sinks and diagnostics. Included by java-values-direct-flow.xsl.
-->
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:map="http://www.w3.org/2005/xpath-functions/map"
                xmlns:jv="urn:java-value-flow"
                xmlns:fd="urn:flowdigger:ref"
                exclude-result-prefixes="xs map jv fd">

    <xsl:variable name="jv:root" as="document-node()?" select="/"/>
    <xsl:variable name="jv:types" as="element(type)*" select="/*/types/type"/>

    <xsl:key name="jv:type" match="/*/types/type" use="@name"/>
    <xsl:key name="jv:method" match="/*/methods/method" use="concat(@owner, '#', @name)"/>

    <!-- Supertype closure (including the type itself) per known type, computed once. -->
    <xsl:variable name="jv:supertype-map" as="map(xs:string, xs:string*)"
            select="map:merge(for $n in distinct-values($jv:types/@name ! string()) return map:entry($n, jv:supertypes-of($n, ())))"/>

    <!-- Concrete subtypes per supertype, computed once. -->
    <xsl:variable name="jv:implementor-map" as="map(xs:string, xs:string*)"
            select="map:merge(for $t in $jv:types[not(@kind = 'interface') and not(@abstract = 'true')],
                                  $n in string($t/@name),
                                  $s in $jv:supertype-map($n)[. ne $n]
                              return map:entry($s, $n),
                              map { 'duplicates': 'combine' })"/>

    <xsl:variable name="jv:primary-types" as="xs:string*"
            select="$jv:types[annotation/@name = 'org.springframework.context.annotation.Primary']/@name ! string()"/>

    <xsl:function name="jv:supertypes" as="xs:string*">
        <xsl:param name="name" as="xs:string"/>
        <xsl:sequence select="if (map:contains($jv:supertype-map, $name)) then $jv:supertype-map($name) else $name[. ne '']"/>
    </xsl:function>

    <xsl:function name="jv:supertypes-of" as="xs:string*">
        <xsl:param name="todo" as="xs:string*"/>
        <xsl:param name="seen" as="xs:string*"/>
        <xsl:variable name="new" select="distinct-values($todo[. ne '' and not(. = $seen)])"/>
        <xsl:sequence select="if (empty($new)) then $seen
                else jv:supertypes-of((for $t in $new return key('jv:type', $t, $jv:root))/(extends | implements)/@type ! string(), ($seen, $new))"/>
    </xsl:function>

    <!-- Methods of the merged graph by owner(s) and name, via index. -->
    <xsl:function name="jv:methods-named" as="element(method)*" cache="yes">
        <xsl:param name="owners" as="xs:string*"/>
        <xsl:param name="name" as="xs:string"/>
        <xsl:sequence select="if (empty($jv:root)) then () else
                (for $o in distinct-values($owners) return key('jv:method', concat($o, '#', $name), $jv:root)) | ()"/>
    </xsl:function>

    <!-- Highest priority catalog rule for a call on owner (or a supertype), name and arity. -->
    <xsl:function name="jv:rule" as="element(rule)?" cache="yes">
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="name" as="xs:string"/>
        <xsl:param name="arity" as="xs:integer"/>
        <xsl:variable name="owners" select="jv:supertypes($owner)"/>
        <xsl:variable name="matches" select="$jv:catalog[@method][@owner = $owners][$name = tokenize(@names, ' ')]
                [xs:integer(@min-args) le $arity][xs:integer(@max-args) lt 0 or $arity le xs:integer(@max-args)]"/>
        <xsl:sequence select="sort($matches, (), function($r) { - xs:integer(($r/@priority, 0)[1]) })[1]"/>
    </xsl:function>

    <xsl:function name="jv:entry-rule" as="element(rule)?" cache="yes">
        <xsl:param name="annotation" as="xs:string"/>
        <xsl:sequence select="sort($jv:catalog[@role = 'entry'][@annotation = $annotation], (),
                function($r) { - xs:integer(($r/@priority, 0)[1]) })[1]"/>
    </xsl:function>

    <!-- Owner of a call; chained receivers take the return type of the resolved inner call. -->
    <xsl:function name="jv:call-owner" as="xs:string" cache="yes">
        <xsl:param name="call" as="element(call)"/>
        <xsl:param name="methods" as="element(method)*"/>
        <xsl:choose>
            <xsl:when test="normalize-space($call/@owner) ne ''">
                <xsl:sequence select="string($call/@owner)"/>
            </xsl:when>
            <xsl:when test="normalize-space($call/@receiver-call) ne ''">
                <xsl:variable name="inner" select="$call/../call[@id = $call/@receiver-call][1]"/>
                <xsl:variable name="inner-owner" select="if ($inner) then jv:call-owner($inner, $methods) else ''"/>
                <xsl:variable name="callee" select="if ($inner) then jv:callee($inner, $methods) else ()"/>
                <xsl:variable name="rule" select="if ($inner and empty($callee) and $inner-owner ne '')
                        then jv:rule($inner-owner, string($inner/@name), count($inner/arguments/argument)) else ()"/>
                <xsl:sequence select="if ($callee) then string($callee[1]/@return-type)
                        else if ($rule/@role = 'passthrough' and tokenize($rule/@from, ' ') = 'receiver'
                                 and tokenize($rule/@to, ' ') = 'return') then $inner-owner
                        else ''"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:sequence select="''"/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:function>

    <!-- Concrete types implementing or extending a type, per the merged type facts. -->
    <xsl:function name="jv:implementors" as="xs:string*">
        <xsl:param name="name" as="xs:string"/>
        <xsl:sequence select="if (map:contains($jv:implementor-map, $name)) then $jv:implementor-map($name) else ()"/>
    </xsl:function>

    <!--
      Callees of a call: the unique method on the call owner (by arity, then exact parameter types);
      otherwise class hierarchy analysis over implementors (@Primary narrows), then inherited methods.
    -->
    <xsl:function name="jv:callee" as="element(method)*" cache="yes">
        <xsl:param name="call" as="element(call)"/>
        <xsl:param name="methods" as="element(method)*"/>
        <xsl:variable name="owner" select="jv:call-owner($call, $methods)"/>
        <xsl:variable name="arity" select="count($call/arguments/argument)"/>
        <xsl:variable name="candidates" select="jv:methods-named($owner, string($call/@name))
                [count(parameters/parameter) = $arity]" as="element(method)*"/>
        <xsl:variable name="exact" as="element(method)*">
            <xsl:for-each select="$candidates">
                <xsl:variable name="candidate" select="."/>
                <xsl:if test="every $argument in $call/arguments/argument satisfies
                        $argument/@type ne '' and
                        string($candidate/parameters/parameter[@position = $argument/@position]/@type)
                        = string($argument/@type)">
                    <xsl:sequence select="."/>
                </xsl:if>
            </xsl:for-each>
        </xsl:variable>
        <xsl:choose>
            <xsl:when test="count($candidates) = 1"><xsl:sequence select="$candidates"/></xsl:when>
            <xsl:when test="count($exact) = 1"><xsl:sequence select="$exact"/></xsl:when>
            <xsl:when test="exists($candidates) or $owner eq '' or empty($jv:types)"/>
            <xsl:otherwise>
                <xsl:variable name="implementors" select="jv:implementors($owner)"/>
                <xsl:variable name="implementations" select="jv:methods-named($implementors, string($call/@name))
                        [count(parameters/parameter) = $arity]"/>
                <xsl:variable name="primary" select="$implementations[@owner = $jv:primary-types]"/>
                <xsl:variable name="inherited" select="jv:methods-named(jv:supertypes($owner)[. ne $owner], string($call/@name))
                        [count(parameters/parameter) = $arity]"/>
                <xsl:sequence select="if (exists($primary)) then $primary
                        else if (exists($implementations)) then $implementations
                        else $inherited"/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:function>

    <!-- SQL analysis ======================================================= -->

    <xsl:function name="jv:sql-split" as="xs:string*">
        <xsl:param name="text" as="xs:string?"/>
        <xsl:analyze-string select="string($text)" regex="([^,()']|'[^']*'|\([^()]*\))+">
            <xsl:matching-substring>
                <xsl:sequence select="normalize-space(.)"/>
            </xsl:matching-substring>
        </xsl:analyze-string>
    </xsl:function>

    <xsl:function name="jv:placeholders" as="xs:integer">
        <xsl:param name="text" as="xs:string?"/>
        <xsl:sequence select="string-length(replace(replace(string($text), &quot;'[^']*'&quot;, ''), '[^?]', ''))"/>
    </xsl:function>

    <!--
      Lightweight DML analyzer. Returns a map with keys:
        op            insert | update | merge | delete | select | routine | unknown
        tables        target (DML) or source (select) objects
        placeholders  column per positional placeholder ('' when unknown)
        routine       routine name for anonymous blocks and call escapes
    -->
    <xsl:function name="jv:sql" as="map(*)" cache="yes">
        <xsl:param name="sql" as="xs:string"/>
        <xsl:variable name="s" select="normalize-space(replace(replace($sql, '--[^&#10;]*', ''), '/\*.*?\*/', '', 's'))"/>
        <xsl:variable name="ident" select="'([A-Za-z_][A-Za-z0-9_$#]*(\.[A-Za-z_][A-Za-z0-9_$#]*)*|&quot;[^&quot;]+&quot;(\.&quot;[^&quot;]+&quot;)*)'"/>
        <xsl:choose>
            <xsl:when test="matches($s, concat('^begin\s+', $ident, '\s*(\(.*\))?\s*;\s*end\s*;?$'), 'i')">
                <xsl:sequence select="map { 'op': 'routine', 'routine': replace($s, concat('^begin\s+', $ident, '.*$'), '$1', 'i') }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^\{\s*(\?\s*=\s*)?call\s+', $ident), 'i')">
                <xsl:sequence select="map { 'op': 'routine',
                        'routine': replace($s, concat('^\{\s*(\?\s*=\s*)?call\s+', $ident, '.*$'), '$2', 'i') }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^call\s+', $ident), 'i')">
                <xsl:sequence select="map { 'op': 'routine', 'routine': replace($s, concat('^call\s+', $ident, '.*$'), '$1', 'i') }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^insert\s+into\s+', $ident, '\s*\(([^)]*)\)\s*values\s*\((.*)\)\s*;?$'), 'i')">
                <xsl:variable name="table" select="replace($s, concat('^insert\s+into\s+', $ident, '.*$'), '$1', 'i')"/>
                <xsl:variable name="columns" select="jv:sql-split(replace($s, concat('^insert\s+into\s+', $ident, '\s*\(([^)]*)\).*$'), '$4', 'i'))"/>
                <xsl:variable name="values" select="jv:sql-split(replace($s, '^.*?\svalues\s*\((.*)\)\s*;?$', '$1', 'i'))"/>
                <xsl:sequence select="map { 'op': 'insert', 'tables': $table,
                        'placeholders': for $i in 1 to count($values)
                                        return for $p in 1 to jv:placeholders($values[$i]) return string($columns[$i]) }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^insert\s+into\s+', $ident), 'i')">
                <xsl:sequence select="map { 'op': 'insert', 'tables': replace($s, concat('^insert\s+into\s+', $ident, '.*$'), '$1', 'i'),
                        'placeholders': for $p in 1 to jv:placeholders($s) return '' }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^update\s+', $ident, '(\s+[A-Za-z_][A-Za-z0-9_]*)?\s+set\s'), 'i')">
                <xsl:variable name="table" select="replace($s, concat('^update\s+', $ident, '.*$'), '$1', 'i')"/>
                <xsl:variable name="rest" select="replace($s, '^.*?\sset\s+', '', 'i')"/>
                <xsl:variable name="set" select="if (matches($rest, '\swhere\s', 'i')) then replace($rest, '\swhere\s.*$', '', 'i') else $rest"/>
                <xsl:variable name="set-placeholders" as="xs:string*">
                    <xsl:for-each select="jv:sql-split($set)">
                        <xsl:variable name="column" select="if (matches(., '^[^=]+=')) then normalize-space(replace(., '^([^=]+)=.*$', '$1')) else ''"/>
                        <xsl:sequence select="for $p in 1 to jv:placeholders(.) return replace($column, '^.*\.', '')"/>
                    </xsl:for-each>
                </xsl:variable>
                <xsl:sequence select="map { 'op': 'update', 'tables': $table,
                        'placeholders': ($set-placeholders, for $p in 1 to jv:placeholders(substring($rest, string-length($set) + 1)) return '') }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^merge\s+into\s+', $ident), 'i')">
                <xsl:sequence select="map { 'op': 'merge', 'tables': replace($s, concat('^merge\s+into\s+', $ident, '.*$'), '$1', 'i'),
                        'placeholders': for $p in 1 to jv:placeholders($s) return '' }"/>
            </xsl:when>
            <xsl:when test="matches($s, concat('^delete\s+(from\s+)?', $ident), 'i')">
                <xsl:sequence select="map { 'op': 'delete', 'tables': replace($s, concat('^delete\s+(from\s+)?', $ident, '.*$'), '$2', 'i'),
                        'placeholders': for $p in 1 to jv:placeholders($s) return '' }"/>
            </xsl:when>
            <xsl:when test="matches($s, '^(select|with)\s', 'i')">
                <xsl:variable name="tables" as="xs:string*">
                    <xsl:analyze-string select="$s" regex="{concat('\s(from|join)\s+', $ident)}" flags="i">
                        <xsl:matching-substring>
                            <xsl:sequence select="regex-group(2)"/>
                        </xsl:matching-substring>
                    </xsl:analyze-string>
                </xsl:variable>
                <xsl:sequence select="map { 'op': 'select', 'tables': distinct-values($tables),
                        'placeholders': for $p in 1 to jv:placeholders($s) return '' }"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:sequence select="map { 'op': 'unknown' }"/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:function>

    <!-- Qualified SQL object as [schema, object] using default-schema when unqualified. -->
    <xsl:function name="jv:sql-object" as="xs:string+">
        <xsl:param name="name" as="xs:string"/>
        <xsl:variable name="ident" select="fd:sql-ident($name)"/>
        <xsl:variable name="parts" select="tokenize($ident, '\.')"/>
        <xsl:sequence select="if (count($parts) gt 1) then ($parts[1], string-join($parts[position() gt 1], '.'))
                else (fd:sql-ident($default-schema), $ident)"/>
    </xsl:function>

    <!-- Routines may be package members (pkg.proc): only a default-schema qualifier is a schema. -->
    <xsl:function name="jv:routine-object" as="xs:string+">
        <xsl:param name="name" as="xs:string"/>
        <xsl:variable name="ident" select="fd:sql-ident($name)"/>
        <xsl:variable name="schema" select="fd:sql-ident($default-schema)"/>
        <xsl:sequence select="if ($schema ne '' and starts-with($ident, concat($schema, '.'))) then ($schema, substring-after($ident, concat($schema, '.')))
                else if ($schema eq '' and contains($ident, '.')) then (substring-before($ident, '.'), substring-after($ident, '.'))
                else ($schema, $ident)"/>
    </xsl:function>

    <xsl:function name="jv:sql-node" as="xs:string">
        <xsl:param name="object" as="xs:string+"/>
        <xsl:sequence select="string-join($object[. ne ''], '.')"/>
    </xsl:function>

    <!-- Emission =========================================================== -->

    <xsl:template name="jv:diagnostic">
        <xsl:param name="code" as="xs:string"/>
        <xsl:param name="method" as="element(method)"/>
        <xsl:param name="call" as="element(call)?"/>
        <xsl:param name="owner" as="xs:string?"/>
        <xsl:param name="detail" as="xs:string?"/>
        <diagnostic code="{$code}" method="{$method/@id}" evidence="{jv:evidence($method, string(($call/@line, $method/@line)[1]))}">
            <xsl:if test="$call">
                <xsl:attribute name="call" select="concat($owner, '.', $call/@name, '/', count($call/arguments/argument))"/>
            </xsl:if>
            <xsl:if test="normalize-space($detail) ne ''"><xsl:attribute name="detail" select="$detail"/></xsl:if>
        </diagnostic>
    </xsl:template>

    <xsl:template name="jv:entries">
        <xsl:param name="method" as="element(method)"/>
        <xsl:for-each select="$method/annotation">
            <xsl:variable name="annotation" select="."/>
            <xsl:variable name="rule" select="jv:entry-rule(string(@name))"/>
            <xsl:if test="$rule">
                <xsl:variable name="class-path" select="string(($jv:types[@name = $method/@owner]/annotation[@name = $rule/@path-annotation]
                        /value[@name = ('value', 'path')]/@text)[1])"/>
                <xsl:variable name="own" select="string(($annotation/value[@name = ('value', 'path', 'destination', 'topics', 'queues', 'cron', 'fixedRate', 'fixedDelay')]/@text)[1])"/>
                <xsl:variable name="label" select="if ($rule/@channel = 'http')
                        then concat($rule/@verb, ' ', replace(concat('/', $class-path, '/', $own), '/+', '/') ! (if (. ne '/' and ends-with(., '/')) then substring(., 1, string-length(.) - 1) else .))
                        else if ($own ne '') then $own else fd:java-member(string($method/@id))"/>
                <xsl:variable name="channel" select="string(($rule/@channel, 'entry')[1])"/>
                <xsl:variable name="entry" select="concat('entry|', $channel, '|', $label)"/>
                <xsl:call-template name="jv:direct-flow">
                    <xsl:with-param name="source" select="$entry"/>
                    <xsl:with-param name="target" select="concat('java|', $method/@id)"/>
                    <xsl:with-param name="operation" select="'entry'"/>
                    <xsl:with-param name="status" select="'DECLARED'"/>
                    <xsl:with-param name="method" select="$method"/>
                    <xsl:with-param name="position" select="string($method/@line)"/>
                    <xsl:with-param name="kind" select="'call'"/>
                    <xsl:with-param name="source-ref" select="fd:ref('entry', $channel, $label)"/>
                    <xsl:with-param name="target-ref" select="fd:ref('method', 'java', fd:java-member(string($method/@id)))"/>
                    <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                </xsl:call-template>
                <xsl:for-each select="$method/parameters/parameter">
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="$entry"/>
                        <xsl:with-param name="target" select="string(@id)"/>
                        <xsl:with-param name="operation" select="'entry'"/>
                        <xsl:with-param name="status" select="'DECLARED'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($method/@line)"/>
                        <xsl:with-param name="source-ref" select="fd:ref('entry', $channel, $label)"/>
                        <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                    </xsl:call-template>
                </xsl:for-each>
            </xsl:if>
        </xsl:for-each>
    </xsl:template>

    <xsl:template name="jv:routine-flow">
        <xsl:param name="method" as="element(method)"/>
        <xsl:param name="call" as="element(call)"/>
        <xsl:param name="rule" as="element(rule)"/>
        <xsl:param name="routine" as="xs:string"/>
        <xsl:variable name="object" select="jv:routine-object($routine)"/>
        <xsl:call-template name="jv:direct-flow">
            <xsl:with-param name="source" select="concat('java|', $method/@id)"/>
            <xsl:with-param name="target" select="jv:sql-node($object)"/>
            <xsl:with-param name="operation" select="'proc-call'"/>
            <xsl:with-param name="status" select="'APPROXIMATE'"/>
            <xsl:with-param name="method" select="$method"/>
            <xsl:with-param name="position" select="string($call/@line)"/>
            <xsl:with-param name="kind" select="'call'"/>
            <xsl:with-param name="source-ref" select="fd:ref('method', 'java', fd:java-member(string($method/@id)))"/>
            <xsl:with-param name="target-ref" select="fd:sql-ref('routine', $object[1], $object[2])"/>
            <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
            <xsl:with-param name="routine-ref" select="fd:sql-ref('routine', $object[1], $object[2])"/>
        </xsl:call-template>
    </xsl:template>

    <xsl:function name="jv:argument-reads" as="xs:string*">
        <xsl:param name="call" as="element(call)"/>
        <xsl:param name="position" as="xs:integer"/>
        <xsl:sequence select="$call/arguments/argument[xs:integer(@position) = $position]/read/@ref ! string()"/>
    </xsl:function>

    <xsl:template name="jv:catalog-call">
        <xsl:param name="method" as="element(method)"/>
        <xsl:param name="call" as="element(call)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="rule" as="element(rule)"/>
        <xsl:variable name="role" select="string($rule/@role)"/>
        <xsl:choose>
            <xsl:when test="$role = 'passthrough'">
                <xsl:variable name="sources" as="xs:string*">
                    <xsl:for-each select="tokenize($rule/@from, '\s+')">
                        <xsl:sequence select="if (. = 'receiver') then string($call/@receiver)[. ne '']
                                else if (. = 'args') then $call/arguments/argument/read/@ref ! string()
                                else if (starts-with(., 'arg:')) then jv:argument-reads($call, xs:integer(substring-after(., 'arg:')) + 1)
                                else ()"/>
                    </xsl:for-each>
                </xsl:variable>
                <xsl:variable name="targets" select="tokenize($rule/@to, '\s+') ! (if (. = 'return') then string($call/@result-id)
                        else if (. = 'receiver') then string($call/@receiver) else ())[. ne '']"/>
                <xsl:for-each select="distinct-values($sources)">
                    <xsl:variable name="source" select="."/>
                    <xsl:for-each select="$targets[. ne $source]">
                        <xsl:call-template name="jv:direct-flow">
                            <xsl:with-param name="source" select="$source"/>
                            <xsl:with-param name="target" select="."/>
                            <xsl:with-param name="operation" select="'passthrough'"/>
                            <xsl:with-param name="status" select="'APPROXIMATE'"/>
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="position" select="string($call/@line)"/>
                            <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                        </xsl:call-template>
                    </xsl:for-each>
                </xsl:for-each>
            </xsl:when>
            <xsl:when test="$role = 'sql-carrier'">
                <xsl:variable name="argument" select="$call/arguments/argument[xs:integer(@position) = xs:integer($rule/@sql-arg) + 1]"/>
                <xsl:variable name="sql" select="string(($argument/@value,
                        $method/value-flows/value-flow[@target = $argument/read/@ref][@value]/@value)[1])"/>
                <xsl:choose>
                    <xsl:when test="$sql eq ''">
                        <xsl:call-template name="jv:diagnostic">
                            <xsl:with-param name="code" select="'dynamic-sql'"/>
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="call" select="$call"/>
                            <xsl:with-param name="owner" select="$owner"/>
                        </xsl:call-template>
                    </xsl:when>
                    <xsl:otherwise>
                        <xsl:call-template name="jv:sql-flows">
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="call" select="$call"/>
                            <xsl:with-param name="owner" select="$owner"/>
                            <xsl:with-param name="rule" select="$rule"/>
                            <xsl:with-param name="sql" select="$sql"/>
                        </xsl:call-template>
                    </xsl:otherwise>
                </xsl:choose>
            </xsl:when>
            <xsl:when test="$role = 'proc-call'">
                <xsl:variable name="argument" select="$call/arguments/argument[xs:integer(@position) = xs:integer(($rule/@name-arg, 0)[1]) + 1]"/>
                <xsl:variable name="name" select="string(($argument/@value,
                        $method/value-flows/value-flow[@target = $argument/read/@ref][@value]/@value)[1])"/>
                <xsl:choose>
                    <xsl:when test="$name eq ''">
                        <xsl:call-template name="jv:diagnostic">
                            <xsl:with-param name="code" select="'dynamic-routine'"/>
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="call" select="$call"/>
                            <xsl:with-param name="owner" select="$owner"/>
                        </xsl:call-template>
                    </xsl:when>
                    <xsl:otherwise>
                        <xsl:call-template name="jv:routine-flow">
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="call" select="$call"/>
                            <xsl:with-param name="rule" select="$rule"/>
                            <xsl:with-param name="routine" select="$name"/>
                        </xsl:call-template>
                    </xsl:otherwise>
                </xsl:choose>
            </xsl:when>
            <xsl:when test="$role = 'sink'">
                <xsl:variable name="target-type" select="if ($rule/@target = 'entity-of-argument')
                        then string(($call/arguments/argument[1]/@type[. ne ''], $owner)[1]) else $owner"/>
                <xsl:for-each select="distinct-values($call/arguments/argument/read/@ref)">
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="."/>
                        <xsl:with-param name="target" select="concat('java|', $target-type, '|sink')"/>
                        <xsl:with-param name="operation" select="'sink'"/>
                        <xsl:with-param name="status" select="'APPROXIMATE'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($call/@line)"/>
                        <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                    </xsl:call-template>
                </xsl:for-each>
            </xsl:when>
            <xsl:when test="$role = 'source'">
                <xsl:call-template name="jv:direct-flow">
                    <xsl:with-param name="source" select="concat('source|', $rule/@id, '|', $owner, '.', $call/@name)"/>
                    <xsl:with-param name="target" select="string($call/@result-id)"/>
                    <xsl:with-param name="operation" select="'source'"/>
                    <xsl:with-param name="status" select="'APPROXIMATE'"/>
                    <xsl:with-param name="method" select="$method"/>
                    <xsl:with-param name="position" select="string($call/@line)"/>
                    <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                </xsl:call-template>
            </xsl:when>
        </xsl:choose>
    </xsl:template>

    <xsl:template name="jv:sql-flows">
        <xsl:param name="method" as="element(method)"/>
        <xsl:param name="call" as="element(call)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="rule" as="element(rule)"/>
        <xsl:param name="sql" as="xs:string"/>
        <xsl:variable name="analysis" select="jv:sql($sql)"/>
        <xsl:variable name="op" select="$analysis?op"/>
        <xsl:choose>
            <xsl:when test="$op = 'routine'">
                <xsl:call-template name="jv:routine-flow">
                    <xsl:with-param name="method" select="$method"/>
                    <xsl:with-param name="call" select="$call"/>
                    <xsl:with-param name="rule" select="$rule"/>
                    <xsl:with-param name="routine" select="$analysis?routine"/>
                </xsl:call-template>
            </xsl:when>
            <xsl:when test="$op = 'unknown'">
                <xsl:call-template name="jv:diagnostic">
                    <xsl:with-param name="code" select="'unparsed-sql'"/>
                    <xsl:with-param name="method" select="$method"/>
                    <xsl:with-param name="call" select="$call"/>
                    <xsl:with-param name="owner" select="$owner"/>
                    <xsl:with-param name="detail" select="substring($sql, 1, 120)"/>
                </xsl:call-template>
            </xsl:when>
            <xsl:when test="$op = 'select'">
                <xsl:for-each select="$analysis?tables">
                    <xsl:variable name="object" select="jv:sql-object(.)"/>
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="jv:sql-node($object)"/>
                        <xsl:with-param name="target" select="string($call/@result-id)"/>
                        <xsl:with-param name="operation" select="'sql-read'"/>
                        <xsl:with-param name="status" select="'APPROXIMATE'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($call/@line)"/>
                        <xsl:with-param name="source-ref" select="fd:sql-ref('table', $object[1], $object[2])"/>
                        <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                        <xsl:with-param name="precision" select="'coarse'"/>
                    </xsl:call-template>
                </xsl:for-each>
            </xsl:when>
            <xsl:otherwise>
                <xsl:variable name="object" select="jv:sql-object(string($analysis?tables[1]))"/>
                <xsl:variable name="table-node" select="jv:sql-node($object)"/>
                <xsl:variable name="table-ref" select="fd:sql-ref('table', $object[1], $object[2])"/>
                <xsl:variable name="bind" select="tokenize(string($rule/@bind-args), '\.\.')"/>
                <xsl:variable name="from" select="if ($bind[1] castable as xs:integer) then xs:integer($bind[1]) + 1 else 0"/>
                <xsl:variable name="to" select="if ($bind[2] castable as xs:integer) then xs:integer($bind[2]) + 1 else 1000000"/>
                <xsl:variable name="bound" select="if ($from gt 0 and not($rule/@bind-style = 'named'))
                        then $call/arguments/argument[xs:integer(@position) ge $from and xs:integer(@position) le $to] else ()"/>
                <xsl:variable name="placeholders" select="$analysis?placeholders"/>
                <xsl:variable name="columns" select="distinct-values(for $a in $bound return $placeholders[xs:integer($a/@position) - $from + 1][. ne ''])"/>
                <xsl:for-each select="$bound">
                    <xsl:variable name="column" select="string($placeholders[xs:integer(current()/@position) - $from + 1])"/>
                    <xsl:variable name="target" select="if ($column ne '') then concat($table-node, '.', fd:sql-ident($column)) else $table-node"/>
                    <xsl:variable name="target-ref" select="if ($column ne '')
                            then fd:sql-ref('column', $object[1], concat($object[2], '.', fd:sql-ident($column))) else $table-ref"/>
                    <xsl:for-each select="distinct-values(read/@ref)">
                        <xsl:call-template name="jv:direct-flow">
                            <xsl:with-param name="source" select="."/>
                            <xsl:with-param name="target" select="$target"/>
                            <xsl:with-param name="operation" select="concat('sql-', $op)"/>
                            <xsl:with-param name="status" select="'APPROXIMATE'"/>
                            <xsl:with-param name="method" select="$method"/>
                            <xsl:with-param name="position" select="string($call/@line)"/>
                            <xsl:with-param name="target-ref" select="$target-ref"/>
                            <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                            <xsl:with-param name="precision" select="if ($column ne '') then 'column' else 'coarse'"/>
                        </xsl:call-template>
                    </xsl:for-each>
                </xsl:for-each>
                <xsl:for-each select="$columns">
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="concat($table-node, '.', fd:sql-ident(.))"/>
                        <xsl:with-param name="target" select="$table-node"/>
                        <xsl:with-param name="operation" select="'contained-in'"/>
                        <xsl:with-param name="status" select="'PROVEN'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($call/@line)"/>
                        <xsl:with-param name="source-ref" select="fd:sql-ref('column', $object[1], concat($object[2], '.', fd:sql-ident(.)))"/>
                        <xsl:with-param name="target-ref" select="$table-ref"/>
                        <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                        <xsl:with-param name="precision" select="'coarse'"/>
                    </xsl:call-template>
                </xsl:for-each>
                <xsl:if test="empty($bound)">
                    <xsl:call-template name="jv:direct-flow">
                        <xsl:with-param name="source" select="concat('java|', $method/@id)"/>
                        <xsl:with-param name="target" select="$table-node"/>
                        <xsl:with-param name="operation" select="concat('sql-', $op)"/>
                        <xsl:with-param name="status" select="'APPROXIMATE'"/>
                        <xsl:with-param name="method" select="$method"/>
                        <xsl:with-param name="position" select="string($call/@line)"/>
                        <xsl:with-param name="kind" select="'call'"/>
                        <xsl:with-param name="source-ref" select="fd:ref('method', 'java', fd:java-member(string($method/@id)))"/>
                        <xsl:with-param name="target-ref" select="$table-ref"/>
                        <xsl:with-param name="catalog-rule" select="string($rule/@id)"/>
                        <xsl:with-param name="precision" select="'coarse'"/>
                    </xsl:call-template>
                </xsl:if>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>
</xsl:stylesheet>
