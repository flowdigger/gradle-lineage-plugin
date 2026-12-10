<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet version="3.0"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:f="urn:lineage:sql-domain"
                xmlns:map="http://www.w3.org/2005/xpath-functions/map"
                exclude-result-prefixes="xs f map">
    <xsl:output method="xml" indent="yes"/>
    <xsl:strip-space elements="*"/>
    <xsl:mode on-no-match="shallow-copy"/>

    <xsl:param name="schema-names" as="xs:string" select="''"/>
    <xsl:param name="schema-aliases" as="xs:string" select="'{}'"/>
    <xsl:param name="source-root-uri" as="xs:string" select="''"/>
    <xsl:param name="source-key" as="xs:string" select="''"/>
    <xsl:variable name="aliases" as="map(*)" select="parse-json($schema-aliases)"/>

    <xsl:function name="f:normalized" as="xs:string">
        <xsl:param name="value" as="xs:string?"/>
        <xsl:sequence select="lower-case(normalize-space($value))"/>
    </xsl:function>

    <xsl:function name="f:prefix" as="xs:string">
        <xsl:param name="name" as="xs:string?"/>
        <xsl:sequence select="if (contains($name, '.')) then f:normalized(substring-before($name, '.')) else ''"/>
    </xsl:function>

    <xsl:function name="f:canonical" as="xs:string">
        <xsl:param name="value" as="xs:string?"/>
        <xsl:variable name="normalized" select="f:normalized($value)"/>
        <xsl:sequence select="if (map:contains($aliases, $normalized)) then $aliases($normalized) else $normalized"/>
    </xsl:function>

    <xsl:function name="f:declared-domain" as="xs:string">
        <xsl:param name="definition" as="element()"/>
        <xsl:variable name="package" select="$definition/ancestor::package[1]"/>
        <xsl:variable name="explicit" select="f:normalized(($definition/@schema, $package/@schema)[1])"/>
        <xsl:variable name="name" select="if ($package) then $package/@name else $definition/@name"/>
        <xsl:sequence select="f:canonical(if ($explicit ne '') then $explicit else f:prefix($name))"/>
    </xsl:function>

    <xsl:function name="f:domain" as="xs:string">
        <xsl:param name="definition" as="element()"/>
        <xsl:param name="fallback" as="xs:string"/>
        <xsl:variable name="explicit" select="f:declared-domain($definition)"/>
        <xsl:sequence select="if ($explicit ne '') then $explicit else $fallback"/>
    </xsl:function>

    <xsl:function name="f:package-name" as="xs:string">
        <xsl:param name="package" as="element(package)?"/>
        <xsl:param name="domain" as="xs:string"/>
        <xsl:variable name="name" select="f:normalized($package/@name)"/>
        <xsl:sequence select="if (f:prefix($name) ne '' and f:canonical(f:prefix($name)) = $domain)
                then substring-after($name, '.') else $name"/>
    </xsl:function>

    <xsl:template match="/lineage">
        <xsl:variable name="uri" select="string(base-uri(.))"/>
        <xsl:variable name="relative" select="if ($source-root-uri ne '' and starts-with($uri, $source-root-uri))
                then substring-after($uri, $source-root-uri) else ''"/>
        <xsl:variable name="path-parts" select="tokenize($relative, '/')[position() lt last()] ! f:canonical(.)"/>
        <xsl:variable name="configured" select="tokenize($schema-names, '\|') ! f:canonical(.)[. ne '']"/>
        <xsl:variable name="folder-domains" select="distinct-values($path-parts[. = $configured])"/>
        <xsl:variable name="definitions" select=".//procedure | view" as="element()*"/>
        <xsl:variable name="named-domains" select="distinct-values($definitions ! f:declared-domain(.)[. ne ''])"/>
        <xsl:variable name="root-domain" select="f:canonical(@schema)"/>
        <xsl:variable name="fallback" as="xs:string"
                select="if ($root-domain ne '') then $root-domain
                        else if (count($folder-domains) = 1) then $folder-domains
                        else if (count($configured) = 1) then $configured
                        else if (count($named-domains) = 1) then $named-domains
                        else if (empty($configured) and exists($path-parts)
                                 and not($path-parts[1] = ('procedures', 'views', 'functions', 'packages', 'tables', 'sql')))
                        then $path-parts[1]
                        else ''"/>
        <xsl:variable name="unknown" select="distinct-values(($named-domains, $root-domain[. ne ''])
                [exists($configured) and not(. = $configured)])"/>
        <xsl:if test="exists($unknown)">
            <xsl:sequence select="error(QName('urn:lineage:sql-domain', 'unknown-schema'),
                    concat('SQL definition in ', $uri, ' uses unconfigured schema ', string-join($unknown, ', ')))"/>
        </xsl:if>
        <xsl:if test="exists($definitions[f:domain(., $fallback) = ''])">
            <xsl:sequence select="error(QName('urn:lineage:sql-domain', 'ambiguous-schema'),
                    concat('Cannot determine one SQL schema for ', $uri, '; configured schemas: ',
                           string-join($configured, ', '), '; folder matches: ', string-join($folder-domains, ', '),
                           '; declared schemas: ', string-join($named-domains, ', ')))"/>
        </xsl:if>
        <xsl:variable name="domains" select="distinct-values($definitions ! f:domain(., $fallback))"/>
        <lineage>
            <xsl:copy-of select="@* except (@schema, @source-set)"/>
            <xsl:if test="count($domains) = 1 or (empty($domains) and $fallback ne '')">
                <xsl:attribute name="schema" select="if (exists($domains)) then $domains else $fallback"/>
            </xsl:if>
            <xsl:attribute name="source-set" select="$source-key"/>
            <xsl:apply-templates select="node()">
                <xsl:with-param name="fallback" select="$fallback" tunnel="yes"/>
                <xsl:with-param name="known-domains"
                        select="distinct-values(($configured, $named-domains, $fallback[. ne ''], map:keys($aliases) ! $aliases(.)))"
                        tunnel="yes"/>
            </xsl:apply-templates>
        </lineage>
    </xsl:template>

    <xsl:template match="procedure | view">
        <xsl:param name="fallback" as="xs:string" tunnel="yes"/>
        <xsl:variable name="domain" select="f:domain(., $fallback)"/>
        <xsl:variable name="raw-name" select="f:normalized(@name)"/>
        <xsl:variable name="package" select="f:package-name(ancestor::package[1], $domain)"/>
        <xsl:variable name="name" select="if ($package ne '')
                then (if (starts-with($raw-name, concat($package, '.'))) then $raw-name
                      else concat($package, '.', $raw-name))
                else if (f:prefix($raw-name) ne '' and f:canonical(f:prefix($raw-name)) = $domain)
                then substring-after($raw-name, '.')
                else $raw-name"/>
        <xsl:if test="$name = ''">
            <xsl:sequence select="error(QName('urn:lineage:sql-domain', 'unnamed-definition'),
                    concat('SQL ', local-name(), ' in ', base-uri(.), ' has no name.'))"/>
        </xsl:if>
        <xsl:copy>
            <xsl:copy-of select="@* except (@name, @schema)"/>
            <xsl:attribute name="name" select="$name"/>
            <xsl:attribute name="schema" select="$domain"/>
            <xsl:apply-templates select="node()">
                <xsl:with-param name="domain" select="$domain" tunnel="yes"/>
            </xsl:apply-templates>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="from | to">
        <xsl:param name="domain" as="xs:string" tunnel="yes"/>
        <xsl:variable name="prefix" select="f:canonical(f:prefix(@name))"/>
        <xsl:choose>
            <xsl:when test="$prefix ne '' and ($prefix ne $domain or contains(substring-after(@name, '.'), '.'))">
                <xsl:message select="concat('Omitting cross-domain SQL reference ', @name, ' from schema ', $domain)"/>
                <diagnostic kind="cross-domain-reference" schema="{$domain}" reference="{@name}"
                            resolution-status="UNRESOLVED"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:copy>
                    <xsl:copy-of select="@* except @name"/>
                    <xsl:attribute name="name" select="f:normalized(if ($prefix = $domain) then substring-after(@name, '.') else @name)"/>
                    <xsl:apply-templates select="node()"/>
                </xsl:copy>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <xsl:template match="call">
        <xsl:param name="domain" as="xs:string" tunnel="yes"/>
        <xsl:param name="known-domains" as="xs:string*" tunnel="yes"/>
        <xsl:variable name="qualifier" select="f:normalized(@schema)"/>
        <xsl:variable name="qualifier-domain" select="f:canonical($qualifier)"/>
        <xsl:variable name="procedure" select="f:normalized(@procedure)"/>
        <xsl:variable name="prefix" select="f:canonical(f:prefix($qualifier))"/>
        <xsl:variable name="package" select="f:package-name(ancestor::package[1], $domain)"/>
        <xsl:variable name="foreign" select="($qualifier-domain = $known-domains and $qualifier-domain ne $domain)
                or ($prefix ne '' and $prefix ne $domain)"/>
        <xsl:variable name="ambiguous" select="$qualifier ne '' and $prefix = ''
                and $qualifier-domain ne $domain and $qualifier ne $package"/>
        <xsl:choose>
            <xsl:when test="$foreign">
                <xsl:message select="concat('Omitting cross-domain SQL call ', @schema, '.', @procedure,
                        ' from schema ', $domain)"/>
                <diagnostic kind="cross-domain-call" schema="{$domain}" reference="{@schema}.{@procedure}"
                            resolution-status="UNRESOLVED"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:variable name="local-name" select="if ($prefix = $domain)
                        then concat(substring-after($qualifier, '.'), '.', $procedure)
                        else if ($qualifier ne '' and $qualifier-domain ne $domain)
                        then concat($qualifier, '.', $procedure)
                        else if ($qualifier = '' and $package ne '' and
                                 ancestor::package[1]/procedure[f:normalized(@name) = $procedure])
                        then concat($package, '.', $procedure)
                        else $procedure"/>
                <xsl:copy>
                    <xsl:copy-of select="@* except (@schema, @procedure, @resolution-status)"/>
                    <xsl:attribute name="schema" select="$domain"/>
                    <xsl:attribute name="procedure" select="$local-name"/>
                    <xsl:if test="$ambiguous or @resolution-status">
                        <xsl:attribute name="resolution-status"
                                select="if ($ambiguous) then 'APPROXIMATE' else string(@resolution-status)"/>
                    </xsl:if>
                    <xsl:apply-templates select="node()"/>
                </xsl:copy>
                <xsl:if test="$ambiguous">
                    <diagnostic kind="ambiguous-package-or-schema" schema="{$domain}" reference="{@schema}.{@procedure}"
                                resolution-status="UNRESOLVED"/>
                </xsl:if>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>
</xsl:stylesheet>
