/*
 * Starter grammar for Usergrid's ql query dialect.
 *
 * Examples:
 *   select * where cuisine = 'thai' and rating >= 4.5 order by rating desc
 *   select * where location within 5000 of 35.77, -78.63
 *   name contains 'thai*'
 *   city = 'Munich'                       (select/where are optional)
 */
grammar UsergridQL;

options { caseInsensitive = true; }

query
    : selectClause? (WHERE? expression)? orderByClause? EOF
    ;

selectClause
    : SELECT ( STAR | property (COMMA property)* )
    ;

expression
    : LPAREN expression RPAREN          # parenExpr
    | NOT expression                    # notExpr
    | expression AND expression         # andExpr
    | expression OR expression          # orExpr
    | predicate                         # predicateExpr
    ;

predicate
    : property comparisonOp value                               # comparison
    | property CONTAINS STRING                                  # contains
    | property WITHIN number OF number COMMA number             # within
    ;

comparisonOp
    : EQ_SYM | NE_SYM | LT_SYM | LTE_SYM | GT_SYM | GTE_SYM
    | EQ | LT | LTE | GT | GTE
    ;

value
    : STRING
    | number
    | TRUE
    | FALSE
    | UUID
    ;

number
    : MINUS? (INT | FLOAT)
    ;

orderByClause
    : ORDER BY sortSpec (COMMA sortSpec)*
    ;

sortSpec
    : property (ASC | DESC)?
    ;

property
    : ID (DOT ID)*
    ;

// ---- Keywords (must precede ID) ----
SELECT   : 'select';
WHERE    : 'where';
AND      : 'and';
OR       : 'or';
NOT      : 'not';
CONTAINS : 'contains';
WITHIN   : 'within';
OF       : 'of';
ORDER    : 'order';
BY       : 'by';
ASC      : 'asc';
DESC     : 'desc';
TRUE     : 'true';
FALSE    : 'false';
EQ       : 'eq';
LT       : 'lt';
LTE      : 'lte';
GT       : 'gt';
GTE      : 'gte';

// ---- Symbols ----
EQ_SYM  : '=';
NE_SYM  : '!=' | '<>';
LTE_SYM : '<=';
GTE_SYM : '>=';
LT_SYM  : '<';
GT_SYM  : '>';
STAR    : '*';
COMMA   : ',';
DOT     : '.';
LPAREN  : '(';
RPAREN  : ')';
MINUS   : '-';

// ---- Literals ----
UUID   : HEX8 '-' HEX4 '-' HEX4 '-' HEX4 '-' HEX12;
STRING : '\'' ( ~'\'' | '\'\'' )* '\'';
FLOAT  : [0-9]* '.' [0-9]+;
INT    : [0-9]+;
ID     : [a-z_] [a-z0-9_]*;

WS : [ \t\r\n]+ -> skip;

fragment HEX   : [0-9a-f];
fragment HEX4  : HEX HEX HEX HEX;
fragment HEX8  : HEX4 HEX4;
fragment HEX12 : HEX4 HEX4 HEX4;
