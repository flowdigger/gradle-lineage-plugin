<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:map="http://www.w3.org/2005/xpath-functions/map"
                xmlns:jf="urn:java-flow"
                xmlns:jv="urn:java-value-flow"
                exclude-result-prefixes="xs map jf jv">

    <xsl:param name="source-key" as="xs:string" select="''"/>
    <xsl:param name="source-root-uri" as="xs:string" select="''"/>

    <xsl:variable name="jv:type-kinds" as="xs:string+"
                  select="('classDeclaration', 'recordDeclaration', 'enumDeclaration', 'interfaceDeclaration')"/>

    <xsl:function name="jv:owner" as="xs:string">
        <xsl:param name="class" as="element(r)?"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:variable name="names" select="$class/ancestor-or-self::r[@name = $jv:type-kinds]
                /r[@name = 'identifier'][1]/t[@type = 'IDENTIFIER'] ! normalize-space(.)"/>
        <xsl:sequence select="string-join(($package[. ne ''], $names), '.')"/>
    </xsl:function>

    <xsl:function name="jv:type" as="xs:string">
        <xsl:param name="type" as="element(r)?"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="primitive" select="lower-case(normalize-space(string(($type//r[@name = 'primitiveType']/t)[1])))"/>
        <xsl:variable name="class" select="string-join(($type//r[@name = 'classType'])[1]
                /r[@name = 'typeIdentifier']/t[@type = 'IDENTIFIER'] ! normalize-space(.), '.')"/>
        <xsl:variable name="base" select="if ($primitive ne '') then $primitive
                else if ($class = ('String', 'Object', 'Integer', 'Long', 'Boolean', 'Double', 'Float',
                                   'Short', 'Byte', 'Character', 'Number', 'CharSequence'))
                then concat('java.lang.', $class)
                else jf:resolve-type($class, $package, $imports)"/>
        <xsl:sequence select="concat($base, string-join($type//t[@type = 'LBRACK'] ! '[]', ''))"/>
    </xsl:function>

    <xsl:function name="jv:parameters" as="element(r)*">
        <xsl:param name="method" as="element(r)"/>
        <xsl:sequence select="$method/r[@name = 'formalParameters']//r[@name = ('formalParameter', 'lastFormalParameter')]
                [not(ancestor::r[@name = ('formalParameter', 'lastFormalParameter')])]"/>
    </xsl:function>

    <xsl:function name="jv:method-id" as="xs:string">
        <xsl:param name="method" as="element(r)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="name" select="normalize-space(string($method/r[@name = 'identifier'][1]/t[@type = 'IDENTIFIER'][1]))"/>
        <xsl:variable name="types" as="xs:string*">
            <xsl:for-each select="jv:parameters($method)">
                <xsl:sequence select="jv:type(r[@name = 'typeType'][1], $package, $imports)"/>
            </xsl:for-each>
        </xsl:variable>
        <xsl:sequence select="concat($owner, '#', $name, '(', string-join($types, ','), ')')"/>
    </xsl:function>

    <xsl:function name="jv:position" as="xs:string">
        <xsl:param name="node" as="element()?"/>
        <xsl:variable name="token" select="($node/descendant-or-self::t[@line])[1]"/>
        <xsl:sequence select="concat(string($token/@line), ':', string($token/@column))"/>
    </xsl:function>

    <xsl:function name="jv:variable-name" as="xs:string">
        <xsl:param name="node" as="element()?"/>
        <xsl:sequence select="normalize-space(string(($node//r[@name = 'variableDeclaratorId'][1]
                /r[@name = 'identifier']/t[@type = 'IDENTIFIER'])[1]))"/>
    </xsl:function>

    <xsl:function name="jv:field" as="map(*)">
        <xsl:param name="name" as="xs:string"/>
        <xsl:param name="class" as="element(r)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="field" select="($class//r[@name = 'fieldDeclaration']
                [ancestor::r[@name = $jv:type-kinds][1] is $class]
                [.//r[@name = 'variableDeclaratorId']/r[@name = 'identifier']/t[normalize-space(.) = $name]])[1]"/>
        <xsl:variable name="static" select="exists($field/ancestor::r[@name = 'classBodyDeclaration'][1]
                /r[@name = 'modifier']//t[@type = 'STATIC'])"/>
        <xsl:variable name="constant" select="if ($static) then jv:constant(jv:static-final($name, $class)
                /r[@name = 'variableInitializer']/r[@name = 'expression'][1], $class, 0) else ()"/>
        <xsl:sequence select="if ($field) then map:merge((map {
                'id': concat('java|', $owner, '|field|', if ($static) then 'static' else 'this', '|', $name),
                'type': jv:type($field/r[@name = 'typeType'][1], $package, $imports),
                'status': if ($static) then 'PROVEN' else 'APPROXIMATE'
            }, if (exists($constant)) then map { 'value': $constant } else ())) else map {
                'id': concat('__unresolved__|', $owner, '|field|', $name),
                'type': '', 'status': 'UNRESOLVED'
            }"/>
    </xsl:function>

    <xsl:function name="jv:variable" as="map(*)">
        <xsl:param name="name" as="xs:string"/>
        <xsl:param name="context" as="element(r)"/>
        <xsl:param name="method" as="element(r)"/>
        <xsl:param name="class" as="element(r)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="method-id" select="jv:method-id($method, $owner, $package, $imports)"/>
        <xsl:variable name="locals" as="element(r)*">
            <xsl:perform-sort select="$method//r[@name = 'localVariableDeclaration']
                    [ancestor::r[@name = 'methodDeclaration'][1] is $method]
                    //r[@name = 'variableDeclaratorId'][r[@name = 'identifier']/t[normalize-space(.) = $name]]
                    [. &lt;&lt; $context]
                    [some $scope in $context/ancestor::r[@name = 'block']
                     satisfies $scope is ancestor::r[@name = 'block'][1]]">
                <xsl:sort select="count(ancestor::r[@name = 'block'])" data-type="number" order="descending"/>
                <xsl:sort select="number((.//t[@line]/@line)[1])" data-type="number" order="descending"/>
                <xsl:sort select="number((.//t[@column]/@column)[1])" data-type="number" order="descending"/>
            </xsl:perform-sort>
        </xsl:variable>
        <xsl:variable name="parameter" select="jv:parameters($method)[jv:variable-name(.) = $name][1]"/>
        <xsl:choose>
            <xsl:when test="$locals">
                <xsl:variable name="local" select="$locals[1]"/>
                <xsl:sequence select="map {
                    'id': concat('java|', $method-id, '|local|', $name, '@', jv:position($local)),
                    'type': jv:type($local/ancestor::r[@name = 'localVariableDeclaration'][1]/r[@name = 'typeType'][1], $package, $imports),
                    'status': 'PROVEN'
                }"/>
            </xsl:when>
            <xsl:when test="$parameter">
                <xsl:variable name="position" select="index-of(jv:parameters($method) ! generate-id(.), generate-id($parameter))[1]"/>
                <xsl:sequence select="map {
                    'id': concat('java|', $method-id, '|param|', $position, '|', $name),
                    'type': jv:type($parameter/r[@name = 'typeType'][1], $package, $imports),
                    'status': 'PROVEN'
                }"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:sequence select="jv:field($name, $class, $owner, $package, $imports)"/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:function>

    <xsl:function name="jv:reference" as="map(*)?">
        <xsl:param name="expression" as="element(r)?"/>
        <xsl:param name="method" as="element(r)"/>
        <xsl:param name="class" as="element(r)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="simple" select="normalize-space(string($expression/r[@name = 'primary']
                /r[@name = 'identifier']/t[@type = 'IDENTIFIER'][1]))"/>
        <xsl:variable name="field-name" select="normalize-space(string($expression/r[@name = 'identifier']
                /t[@type = 'IDENTIFIER'][1]))"/>
        <xsl:variable name="receiver" select="$expression/r[@name = 'expression'][1]"/>
        <xsl:choose>
            <xsl:when test="$simple ne ''">
                <xsl:sequence select="jv:variable($simple, $expression, $method, $class, $owner, $package, $imports)"/>
            </xsl:when>
            <xsl:when test="$field-name ne '' and $expression/t[@type = 'DOT'] and $receiver/r[@name = 'primary']/t[@type = 'THIS']">
                <xsl:sequence select="jv:field($field-name, $class, $owner, $package, $imports)"/>
            </xsl:when>
            <xsl:when test="$field-name ne '' and $expression/t[@type = 'DOT'] and $receiver">
                <xsl:variable name="object" select="jv:reference($receiver, $method, $class, $owner, $package, $imports)"/>
                <xsl:sequence select="if (exists($object)) then map {
                    'id': concat('java|', $object?type, '|field|receiver=', encode-for-uri($object?id), '|', $field-name),
                    'type': '', 'status': if ($object?status = 'UNRESOLVED' or $object?type = '')
                                         then 'UNRESOLVED' else 'APPROXIMATE'
                } else map {
                    'id': concat('__unresolved__|', $owner, '|field|', $field-name, '@', jv:position($expression)),
                    'type': '', 'status': 'UNRESOLVED'
                }"/>
            </xsl:when>
        </xsl:choose>
    </xsl:function>

    <xsl:function name="jv:call-id" as="xs:string">
        <xsl:param name="expression" as="element(r)"/>
        <xsl:param name="method-id" as="xs:string"/>
        <xsl:sequence select="concat('java|', $method-id, '|call|', jv:position($expression/r[@name = 'methodCall'][1]))"/>
    </xsl:function>

    <xsl:function name="jv:literal-type" as="xs:string">
        <xsl:param name="literal" as="element(r)?"/>
        <xsl:variable name="kind" select="string(($literal//t)[1]/@type)"/>
        <xsl:sequence select="if (contains($kind, 'STRING')) then 'java.lang.String'
                else if (contains($kind, 'CHAR')) then 'char'
                else if (contains($kind, 'FLOAT')) then 'double'
                else if (contains($kind, 'INTEGER') or contains($kind, 'DECIMAL') or contains($kind, 'HEX')) then 'int'
                else if ($kind = ('BOOL_LITERAL', 'TRUE', 'FALSE')) then 'boolean'
                else ''"/>
    </xsl:function>

    <xsl:function name="jv:reads" as="map(*)*">
        <xsl:param name="expression" as="element(r)?"/>
        <xsl:param name="method" as="element(r)"/>
        <xsl:param name="class" as="element(r)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="method-id" select="jv:method-id($method, $owner, $package, $imports)"/>
        <xsl:choose>
            <xsl:when test="empty($expression)"/>
            <xsl:when test="$expression/r[@name = 'methodCall']">
                <xsl:sequence select="map {
                    'id': concat(jv:call-id($expression, $method-id), '|return'),
                    'type': '', 'status': 'APPROXIMATE'
                }"/>
            </xsl:when>
            <xsl:when test="$expression/r[@name = 'primary']/r[@name = 'literal']">
                <xsl:variable name="literal" select="$expression/r[@name = 'primary']/r[@name = 'literal'][1]"/>
                <xsl:sequence select="map {
                    'id': concat('java|', $method-id, '|literal|', jv:position($literal)),
                    'type': jv:literal-type($literal), 'status': 'PROVEN',
                    'value': jv:literal-value($literal)
                }"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:variable name="ref" select="jv:reference($expression, $method, $class, $owner, $package, $imports)"/>
                <xsl:sequence select="if (exists($ref)) then $ref else
                        ($expression/r[@name = 'expression'], $expression/r[@name = 'primary']/r[@name = 'expression'])
                            ! jv:reads(., $method, $class, $owner, $package, $imports)"/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:function>

    <xsl:function name="jv:receiver" as="map(*)">
        <xsl:param name="expression" as="element(r)"/>
        <xsl:param name="method" as="element(r)"/>
        <xsl:param name="class" as="element(r)"/>
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:variable name="receiver" select="$expression/r[@name = 'expression'][1]"/>
        <xsl:variable name="name" select="normalize-space(string($receiver/r[@name = 'primary']
                /r[@name = 'identifier']/t[@type = 'IDENTIFIER'][1]))"/>
        <xsl:variable name="ref" select="if ($receiver) then jv:reference($receiver, $method, $class, $owner, $package, $imports) else ()"/>
        <xsl:sequence select="if (empty($receiver) or $receiver/r[@name = 'primary']/t[@type = 'THIS'])
                then map { 'type': $owner, 'id': concat('java|', $owner, '|this'), 'status': 'APPROXIMATE' }
                else if ($receiver/r[@name = 'methodCall'])
                then map { 'type': '', 'status': 'APPROXIMATE',
                           'call': jv:call-id($receiver, jv:method-id($method, $owner, $package, $imports)),
                           'id': concat(jv:call-id($receiver, jv:method-id($method, $owner, $package, $imports)), '|return') }
                else if ($ref?type ne '') then $ref
                else if ($name ne '' and matches($name, '^[A-Z]'))
                then map { 'type': jf:resolve-type($name, $package, $imports),
                           'id': concat('java|type|', $name), 'status': 'APPROXIMATE' }
                else map { 'type': '', 'id': concat('__unresolved__|receiver|', jv:position($expression)),
                           'status': 'UNRESOLVED' }"/>
    </xsl:function>

    <xsl:function name="jv:literal-value" as="xs:string?">
        <xsl:param name="literal" as="element(r)?"/>
        <xsl:variable name="token" select="($literal//t)[1]"/>
        <xsl:variable name="text" select="replace(string($token), '^\s+|\s+$', '')"/>
        <xsl:sequence select="if ($token/@type = 'TEXT_BLOCK')
                then normalize-space(replace(replace($text, '^&quot;&quot;&quot;|&quot;&quot;&quot;$', ''), '\\&quot;', '&quot;'))
                else if ($token/@type = 'STRING_LITERAL')
                then replace(replace(replace($text, '^&quot;|&quot;$', ''), '\\&quot;', '&quot;'), '\\n', ' ')
                else ()"/>
    </xsl:function>

    <xsl:function name="jv:static-final" as="element(r)?">
        <xsl:param name="name" as="xs:string"/>
        <xsl:param name="class" as="element(r)?"/>
        <xsl:sequence select="($class//r[@name = 'fieldDeclaration'][ancestor::r[@name = $jv:type-kinds][1] is $class]
                [ancestor::r[@name = 'classBodyDeclaration'][1]/r[@name = 'modifier']//t[@type = 'STATIC']]
                [ancestor::r[@name = 'classBodyDeclaration'][1]/r[@name = 'modifier']//t[@type = 'FINAL']]
                //r[@name = 'variableDeclarator'][r[@name = 'variableDeclaratorId']/r[@name = 'identifier']/t[normalize-space(.) = $name]]
                [r[@name = 'variableInitializer']/r[@name = 'expression']])[1]"/>
    </xsl:function>

    <!-- Compile-time String constant of an expression: literals, concatenation and static final fields of the same class. -->
    <xsl:function name="jv:constant" as="xs:string?">
        <xsl:param name="expression" as="element(r)?"/>
        <xsl:param name="class" as="element(r)?"/>
        <xsl:param name="depth" as="xs:integer"/>
        <xsl:variable name="primary" select="$expression/r[@name = 'primary']"/>
        <xsl:variable name="operands" select="$expression/r[@name = 'expression']"/>
        <xsl:choose>
            <xsl:when test="empty($expression) or $depth gt 16"/>
            <xsl:when test="$primary/r[@name = 'literal']">
                <xsl:sequence select="jv:literal-value($primary/r[@name = 'literal'])"/>
            </xsl:when>
            <xsl:when test="$primary/r[@name = 'expression']">
                <xsl:sequence select="jv:constant($primary/r[@name = 'expression'][1], $class, $depth + 1)"/>
            </xsl:when>
            <xsl:when test="$expression/t[@type = 'ADD'] and count($operands) = 2">
                <xsl:variable name="left" select="jv:constant($operands[1], $class, $depth + 1)"/>
                <xsl:variable name="right" select="jv:constant($operands[2], $class, $depth + 1)"/>
                <xsl:sequence select="if (exists($left) and exists($right)) then concat($left, $right) else ()"/>
            </xsl:when>
            <xsl:when test="$primary/r[@name = 'identifier']">
                <xsl:variable name="field" select="jv:static-final(normalize-space($primary/r[@name = 'identifier']), $class)"/>
                <xsl:sequence select="if ($field) then jv:constant($field/r[@name = 'variableInitializer']/r[@name = 'expression'][1],
                        $class, $depth + 1) else ()"/>
            </xsl:when>
            <xsl:when test="$expression/t[@type = 'DOT'] and $expression/r[@name = 'identifier'] and count($operands) = 1
                    and normalize-space($operands/r[@name = 'primary']/r[@name = 'identifier'])
                        = normalize-space($class/r[@name = 'identifier'])">
                <xsl:variable name="field" select="jv:static-final(normalize-space($expression/r[@name = 'identifier']), $class)"/>
                <xsl:sequence select="if ($field) then jv:constant($field/r[@name = 'variableInitializer']/r[@name = 'expression'][1],
                        $class, $depth + 1) else ()"/>
            </xsl:when>
        </xsl:choose>
    </xsl:function>

    <xsl:function name="jv:decl-annotations" as="element(r)*">
        <xsl:param name="declaration" as="element(r)"/>
        <xsl:sequence select="$declaration/ancestor::r[@name = ('typeDeclaration', 'classBodyDeclaration', 'interfaceBodyDeclaration')][1]
                /(r[@name = 'classOrInterfaceModifier'] | r[@name = 'modifier']/r[@name = 'classOrInterfaceModifier'])
                /r[@name = 'annotation']"/>
    </xsl:function>

    <xsl:function name="jv:has-modifier" as="xs:boolean">
        <xsl:param name="declaration" as="element(r)"/>
        <xsl:param name="modifier" as="xs:string"/>
        <xsl:sequence select="exists($declaration/ancestor::r[@name = ('typeDeclaration', 'classBodyDeclaration', 'interfaceBodyDeclaration')][1]
                /(r[@name = 'classOrInterfaceModifier'] | r[@name = 'modifier']/r[@name = 'classOrInterfaceModifier'])
                /t[@type = $modifier])"/>
    </xsl:function>

    <xsl:template name="jv:annotations">
        <xsl:param name="annotations" as="element(r)*"/>
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:for-each select="$annotations">
            <xsl:variable name="simple" select="string-join(r[@name = 'qualifiedName']//t[@type = 'IDENTIFIER'] ! normalize-space(.), '.')"/>
            <annotation name="{jf:resolve-type($simple, $package, $imports)}">
                <xsl:for-each select="r[@name = 'annotationFieldValues']/r[@name = 'annotationFieldValue'] | r[@name = 'elementValue']">
                    <xsl:variable name="value-node" select="(r[@name = ('annotationValue', 'elementValue')], .)[1]"/>
                    <xsl:variable name="strings" select="$value-node//r[@name = 'literal'] ! jv:literal-value(.)"/>
                    <value name="{(r[@name = 'identifier']/t[@type = 'IDENTIFIER'] ! normalize-space(.), 'value')[1]}"
                           text="{if (exists($strings)) then $strings[1] else string-join($value-node//t ! normalize-space(.), '')}"/>
                </xsl:for-each>
            </annotation>
        </xsl:for-each>
    </xsl:template>

    <xsl:template name="jv:types">
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:param name="artifact" as="xs:string"/>
        <types>
            <xsl:for-each select=".//r[@name = $jv:type-kinds]">
                <xsl:variable name="class" select="."/>
                <type name="{jv:owner(., $package)}" kind="{substring-before(@name, 'Declaration')}" source="{$artifact}"
                      abstract="{@name = 'interfaceDeclaration' or jv:has-modifier(., 'ABSTRACT')}">
                    <xsl:for-each select="r[@name = 'typeType'] | r[@name = 'typeList']/r[@name = 'typeType']">
                        <xsl:variable name="keyword" select="(ancestor-or-self::r[parent::r is $class][1]/preceding-sibling::t[@type = ('EXTENDS', 'IMPLEMENTS')])[last()]/@type"/>
                        <xsl:element name="{if ($keyword = 'IMPLEMENTS' or $class/@name = 'interfaceDeclaration') then
                                (if ($class/@name = 'interfaceDeclaration') then 'extends' else 'implements') else 'extends'}">
                            <xsl:attribute name="type" select="jv:type(., $package, $imports)"/>
                        </xsl:element>
                    </xsl:for-each>
                    <xsl:call-template name="jv:annotations">
                        <xsl:with-param name="annotations" select="jv:decl-annotations(.)"/>
                        <xsl:with-param name="package" select="$package"/>
                        <xsl:with-param name="imports" select="$imports"/>
                    </xsl:call-template>
                    <xsl:for-each select="r[@name = 'recordHeader']//r[@name = 'recordComponent']">
                        <component position="{position()}" name="{normalize-space(r[@name = 'identifier'])}"
                                   type="{jv:type(r[@name = 'typeType'][1], $package, $imports)}">
                            <xsl:call-template name="jv:annotations">
                                <xsl:with-param name="annotations" select="r[@name = 'annotation']"/>
                                <xsl:with-param name="package" select="$package"/>
                                <xsl:with-param name="imports" select="$imports"/>
                            </xsl:call-template>
                        </component>
                    </xsl:for-each>
                    <xsl:for-each select=".//r[@name = 'fieldDeclaration'][ancestor::r[@name = $jv:type-kinds][1] is $class]">
                        <xsl:variable name="declaration" select="."/>
                        <xsl:for-each select=".//r[@name = 'variableDeclarator']">
                            <xsl:variable name="name" select="jv:variable-name(.)"/>
                            <xsl:variable name="static" select="jv:has-modifier($declaration, 'STATIC')"/>
                            <xsl:variable name="final" select="jv:has-modifier($declaration, 'FINAL')"/>
                            <xsl:variable name="value" select="if ($static and $final)
                                    then jv:constant(r[@name = 'variableInitializer']/r[@name = 'expression'][1], $class, 0) else ()"/>
                            <field name="{$name}" type="{jv:type($declaration/r[@name = 'typeType'][1], $package, $imports)}"
                                   static="{$static}" final="{$final}">
                                <xsl:if test="exists($value)"><xsl:attribute name="value" select="$value"/></xsl:if>
                                <xsl:call-template name="jv:annotations">
                                    <xsl:with-param name="annotations" select="jv:decl-annotations($declaration)"/>
                                    <xsl:with-param name="package" select="$package"/>
                                    <xsl:with-param name="imports" select="$imports"/>
                                </xsl:call-template>
                            </field>
                        </xsl:for-each>
                    </xsl:for-each>
                </type>
            </xsl:for-each>
        </types>
    </xsl:template>

    <xsl:template name="jv:synthetic-method">
        <xsl:param name="owner" as="xs:string"/>
        <xsl:param name="name" as="xs:string"/>
        <xsl:param name="parameter" as="map(*)?" select="()"/>
        <xsl:param name="return-type" as="xs:string"/>
        <xsl:param name="field" as="xs:string"/>
        <xsl:param name="artifact" as="xs:string"/>
        <xsl:param name="line" as="xs:string"/>
        <xsl:param name="synthetic" as="xs:string"/>
        <xsl:variable name="id" select="concat($owner, '#', $name, '(', string($parameter?type), ')')"/>
        <xsl:variable name="field-id" select="concat('java|', $owner, '|field|this|', $field)"/>
        <method id="{$id}" owner="{$owner}" name="{$name}" source="{$artifact}" line="{$line}"
                return-id="java|{$id}|return" return-type="{$return-type}" synthetic="{$synthetic}">
            <parameters>
                <xsl:if test="exists($parameter)">
                    <parameter position="1" name="{$parameter?name}" id="java|{$id}|param|1|{$parameter?name}" type="{$parameter?type}"/>
                </xsl:if>
            </parameters>
            <value-flows>
                <xsl:choose>
                    <xsl:when test="exists($parameter)">
                        <value-flow source="java|{$id}|param|1|{$parameter?name}" target="{$field-id}" kind="assignment"
                                    line="{$line}" resolution-status="PROVEN"/>
                    </xsl:when>
                    <xsl:otherwise>
                        <value-flow source="{$field-id}" target="java|{$id}|return" kind="return" line="{$line}" resolution-status="PROVEN"/>
                    </xsl:otherwise>
                </xsl:choose>
            </value-flows>
            <calls/>
        </method>
    </xsl:template>

    <xsl:template name="jv:flows">
        <xsl:param name="reads" as="map(*)*"/>
        <xsl:param name="target" as="map(*)"/>
        <xsl:param name="kind" as="xs:string"/>
        <xsl:param name="line" as="xs:string"/>
        <xsl:param name="complex" as="xs:boolean" select="false()"/>
        <xsl:param name="value" as="xs:string?" select="()"/>
        <xsl:for-each select="$reads">
            <value-flow source="{?id}" target="{$target?id}" kind="{$kind}" line="{$line}"
                        resolution-status="{if (?status = 'UNRESOLVED' or $target?status = 'UNRESOLVED') then 'UNRESOLVED'
                                            else if ($complex or ?status = 'APPROXIMATE' or $target?status = 'APPROXIMATE')
                                            then 'APPROXIMATE' else 'PROVEN'}">
                <xsl:if test="exists($value)"><xsl:attribute name="value" select="$value"/></xsl:if>
            </value-flow>
        </xsl:for-each>
    </xsl:template>

    <xsl:template name="jv:extract">
        <xsl:param name="package" as="xs:string"/>
        <xsl:param name="imports" as="map(xs:string, xs:string)"/>
        <xsl:param name="artifact" as="xs:string"/>
        <methods>
            <xsl:for-each select=".//r[@name = ('classDeclaration', 'recordDeclaration', 'enumDeclaration')]">
                <xsl:variable name="class" select="."/>
                <xsl:variable name="owner" select="jv:owner($class, $package)"/>
                <xsl:variable name="explicit" select="$class//r[@name = 'methodDeclaration']
                        [ancestor::r[@name = $jv:type-kinds][1] is $class]"/>
                <xsl:for-each select="$explicit">
                    <xsl:variable name="method" select="."/>
                    <xsl:variable name="id" select="jv:method-id($method, $owner, $package, $imports)"/>
                    <xsl:variable name="return-type" select="if (r[@name = 'typeTypeOrVoid']/t[@type = 'VOID']) then 'void'
                            else jv:type(r[@name = 'typeTypeOrVoid']/r[@name = 'typeType'][1], $package, $imports)"/>
                    <method id="{$id}" owner="{$owner}"
                            name="{normalize-space(r[@name = 'identifier'][1]/t[@type = 'IDENTIFIER'][1])}"
                            source="{$artifact}" line="{jv:position(r[@name = 'identifier'][1])}"
                            return-id="java|{$id}|return" return-type="{$return-type}">
                        <xsl:if test="jv:has-modifier($method, 'STATIC')"><xsl:attribute name="static">true</xsl:attribute></xsl:if>
                        <xsl:call-template name="jv:annotations">
                            <xsl:with-param name="annotations" select="jv:decl-annotations($method)"/>
                            <xsl:with-param name="package" select="$package"/>
                            <xsl:with-param name="imports" select="$imports"/>
                        </xsl:call-template>
                        <parameters>
                            <xsl:for-each select="jv:parameters($method)">
                                <parameter position="{position()}" name="{jv:variable-name(.)}"
                                           id="java|{$id}|param|{position()}|{jv:variable-name(.)}"
                                           type="{jv:type(r[@name = 'typeType'][1], $package, $imports)}">
                                    <xsl:call-template name="jv:annotations">
                                        <xsl:with-param name="annotations" select="r[@name = 'variableModifier']/r[@name = 'annotation']"/>
                                        <xsl:with-param name="package" select="$package"/>
                                        <xsl:with-param name="imports" select="$imports"/>
                                    </xsl:call-template>
                                </parameter>
                            </xsl:for-each>
                        </parameters>
                        <value-flows>
                            <xsl:for-each select="$method//r[@name = 'localVariableDeclaration']
                                    [ancestor::r[@name = 'methodDeclaration'][1] is $method]
                                    //r[@name = 'variableDeclarator'][r[@name = 'variableInitializer']/r[@name = 'expression']]">
                                <xsl:variable name="initializer" select="r[@name = 'variableInitializer']/r[@name = 'expression'][1]"/>
                                <xsl:variable name="target" select="jv:variable(jv:variable-name(.), $initializer, $method,
                                        $class, $owner, $package, $imports)"/>
                                <xsl:call-template name="jv:flows">
                                    <xsl:with-param name="reads" select="jv:reads($initializer, $method, $class, $owner, $package, $imports)"/>
                                    <xsl:with-param name="target" select="$target"/>
                                    <xsl:with-param name="kind" select="'assignment'"/>
                                    <xsl:with-param name="line" select="jv:position(.)"/>
                                    <xsl:with-param name="complex" select="count($initializer/r[@name = 'expression']) gt 1"/>
                                    <xsl:with-param name="value" select="jv:constant($initializer, $class, 0)"/>
                                </xsl:call-template>
                            </xsl:for-each>
                            <xsl:for-each select="$method//r[@name = 'expression'][t[@type = ('ASSIGN', 'ADD_ASSIGN', 'SUB_ASSIGN',
                                    'MUL_ASSIGN', 'DIV_ASSIGN', 'MOD_ASSIGN')]]
                                    [ancestor::r[@name = 'methodDeclaration'][1] is $method]">
                                <xsl:variable name="left" select="r[@name = 'expression'][1]"/>
                                <xsl:variable name="right" select="r[@name = 'expression'][last()]"/>
                                <xsl:variable name="ref" select="jv:reference($left, $method, $class, $owner, $package, $imports)"/>
                                <xsl:variable name="target" select="if (exists($ref)) then $ref else map {
                                        'id': concat('__unresolved__|', $id, '|assignment|', jv:position($left)),
                                        'type': '', 'status': 'UNRESOLVED'
                                    }"/>
                                <xsl:call-template name="jv:flows">
                                    <xsl:with-param name="reads" select="(jv:reads($right, $method, $class, $owner, $package, $imports),
                                            if (not(t[@type = 'ASSIGN'])) then jv:reads($left, $method, $class, $owner, $package, $imports) else ())"/>
                                    <xsl:with-param name="target" select="$target"/>
                                    <xsl:with-param name="kind" select="'assignment'"/>
                                    <xsl:with-param name="line" select="jv:position(.)"/>
                                    <xsl:with-param name="complex" select="not(t[@type = 'ASSIGN']) or count($right/r[@name = 'expression']) gt 1"/>
                                </xsl:call-template>
                            </xsl:for-each>
                            <xsl:for-each select="$method//r[@name = 'statement'][t[@type = 'RETURN']]
                                    [ancestor::r[@name = 'methodDeclaration'][1] is $method]">
                                <xsl:variable name="expression" select="r[@name = 'expression'][1]"/>
                                <xsl:call-template name="jv:flows">
                                    <xsl:with-param name="reads" select="jv:reads($expression, $method, $class, $owner, $package, $imports)"/>
                                    <xsl:with-param name="target" select="map { 'id': concat('java|', $id, '|return'),
                                            'type': '', 'status': 'PROVEN' }"/>
                                    <xsl:with-param name="kind" select="'return'"/>
                                    <xsl:with-param name="line" select="jv:position(.)"/>
                                    <xsl:with-param name="complex" select="count($expression/r[@name = 'expression']) gt 1"/>
                                </xsl:call-template>
                            </xsl:for-each>
                        </value-flows>
                        <calls>
                            <xsl:for-each select="$method//r[@name = 'expression'][r[@name = 'methodCall']]
                                    [ancestor::r[@name = 'methodDeclaration'][1] is $method]">
                                <xsl:variable name="call" select="r[@name = 'methodCall'][1]"/>
                                <xsl:variable name="receiver" select="jv:receiver(., $method, $class, $owner, $package, $imports)"/>
                                <xsl:variable name="call-id" select="jv:call-id(., $id)"/>
                                <call id="{$call-id}" result-id="{$call-id}|return" owner="{$receiver?type}"
                                      receiver="{$receiver?id}" receiver-status="{$receiver?status}"
                                      name="{normalize-space($call/r[@name = 'identifier'][1]/t[@type = 'IDENTIFIER'][1])}"
                                      line="{jv:position($call)}">
                                    <xsl:if test="exists($receiver?call)">
                                        <xsl:attribute name="receiver-call" select="$receiver?call"/>
                                    </xsl:if>
                                    <arguments>
                                        <xsl:for-each select="$call/r[@name = 'arguments']/r[@name = 'expressionList']/r[@name = 'expression']">
                                            <xsl:variable name="reads" select="jv:reads(., $method, $class, $owner, $package, $imports)"/>
                                            <xsl:variable name="value" select="jv:constant(., $class, 0)"/>
                                            <argument position="{position()}"
                                                      type="{if (count($reads) = 1) then $reads[1]?type else ''}">
                                                <xsl:if test="exists($value)"><xsl:attribute name="value" select="$value"/></xsl:if>
                                                <xsl:for-each select="$reads">
                                                    <read ref="{?id}" resolution-status="{?status}"/>
                                                </xsl:for-each>
                                            </argument>
                                        </xsl:for-each>
                                    </arguments>
                                </call>
                            </xsl:for-each>
                        </calls>
                    </method>
                </xsl:for-each>
                <xsl:variable name="explicit-names" select="$explicit ! normalize-space(r[@name = 'identifier'][1])"/>
                <xsl:for-each select="$class/r[@name = 'recordHeader']//r[@name = 'recordComponent']">
                    <xsl:variable name="name" select="normalize-space(r[@name = 'identifier'])"/>
                    <xsl:if test="not($name = $explicit-names)">
                        <xsl:call-template name="jv:synthetic-method">
                            <xsl:with-param name="owner" select="$owner"/>
                            <xsl:with-param name="name" select="$name"/>
                            <xsl:with-param name="return-type" select="jv:type(r[@name = 'typeType'][1], $package, $imports)"/>
                            <xsl:with-param name="field" select="$name"/>
                            <xsl:with-param name="artifact" select="$artifact"/>
                            <xsl:with-param name="line" select="jv:position(r[@name = 'identifier'])"/>
                            <xsl:with-param name="synthetic" select="'record'"/>
                        </xsl:call-template>
                    </xsl:if>
                </xsl:for-each>
                <xsl:variable name="class-lombok" select="jv:decl-annotations($class) ! jf:resolve-type(
                        string-join(r[@name = 'qualifiedName']//t[@type = 'IDENTIFIER'] ! normalize-space(.), '.'), $package, $imports)"/>
                <xsl:for-each select="$class//r[@name = 'fieldDeclaration'][ancestor::r[@name = $jv:type-kinds][1] is $class]
                        [not(jv:has-modifier(., 'STATIC'))]">
                    <xsl:variable name="declaration" select="."/>
                    <xsl:variable name="field-lombok" select="jv:decl-annotations(.) ! jf:resolve-type(
                            string-join(r[@name = 'qualifiedName']//t[@type = 'IDENTIFIER'] ! normalize-space(.), '.'), $package, $imports)"/>
                    <xsl:variable name="lombok" select="($class-lombok, $field-lombok)"/>
                    <xsl:variable name="type" select="jv:type(r[@name = 'typeType'][1], $package, $imports)"/>
                    <xsl:for-each select=".//r[@name = 'variableDeclarator']">
                        <xsl:variable name="name" select="jv:variable-name(.)"/>
                        <xsl:variable name="suffix" select="concat(upper-case(substring($name, 1, 1)), substring($name, 2))"/>
                        <xsl:variable name="getter" select="concat(if ($type = 'boolean') then 'is' else 'get', $suffix)"/>
                        <xsl:if test="$lombok = ('lombok.Data', 'lombok.Getter', 'lombok.Value') and not($getter = $explicit-names)">
                            <xsl:call-template name="jv:synthetic-method">
                                <xsl:with-param name="owner" select="$owner"/>
                                <xsl:with-param name="name" select="$getter"/>
                                <xsl:with-param name="return-type" select="$type"/>
                                <xsl:with-param name="field" select="$name"/>
                                <xsl:with-param name="artifact" select="$artifact"/>
                                <xsl:with-param name="line" select="jv:position(.)"/>
                                <xsl:with-param name="synthetic" select="'lombok'"/>
                            </xsl:call-template>
                        </xsl:if>
                        <xsl:if test="$lombok = ('lombok.Data', 'lombok.Setter') and not($lombok = 'lombok.Value')
                                and not(jv:has-modifier($declaration, 'FINAL')) and not(concat('set', $suffix) = $explicit-names)">
                            <xsl:call-template name="jv:synthetic-method">
                                <xsl:with-param name="owner" select="$owner"/>
                                <xsl:with-param name="name" select="concat('set', $suffix)"/>
                                <xsl:with-param name="parameter" select="map { 'name': $name, 'type': $type }"/>
                                <xsl:with-param name="return-type" select="'void'"/>
                                <xsl:with-param name="field" select="$name"/>
                                <xsl:with-param name="artifact" select="$artifact"/>
                                <xsl:with-param name="line" select="jv:position(.)"/>
                                <xsl:with-param name="synthetic" select="'lombok'"/>
                            </xsl:call-template>
                        </xsl:if>
                    </xsl:for-each>
                </xsl:for-each>
            </xsl:for-each>
        </methods>
    </xsl:template>
</xsl:stylesheet>
