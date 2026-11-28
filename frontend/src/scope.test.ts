import { describe, expect, it } from 'vitest'
import {
  ENTITY_TYPE_GROUPS,
  parseWholeNumber,
  preselectedTypes,
  suggestedGroups,
  toApplicabilityInput,
  validateScope,
  type ScopeForm,
} from './scope'
import type { Nis2EntityType } from './api'

/**
 * Every value of `ApplicabilityInput.nis2.entityTypes` in the contract. A `Record` over the generated type, so the
 * typecheck fails when the contract gains or loses a value; the test below then checks `entityTypes.json` against it.
 */
const CONTRACT_TYPE_SET: Record<Nis2EntityType, true> = {
  ELECTRICITY_SUPPLIER: true, ELECTRICITY_DISTRIBUTION_OPERATOR: true, ELECTRICITY_TRANSMISSION_OPERATOR: true,
  ELECTRICITY_PRODUCER: true, ELECTRICITY_MARKET_OPERATOR: true, ELECTRICITY_MARKET_PARTICIPANT: true,
  CHARGING_POINT_OPERATOR: true, DISTRICT_HEATING_COOLING: true, OIL_PIPELINE_OPERATOR: true, OIL_OPERATOR: true,
  OIL_CENTRAL_STOCKHOLDING: true, GAS_SUPPLIER: true, GAS_DISTRIBUTION_OPERATOR: true, GAS_TRANSMISSION_OPERATOR: true,
  GAS_STORAGE_OPERATOR: true, LNG_OPERATOR: true, NATURAL_GAS_UNDERTAKING: true, GAS_REFINING_OPERATOR: true,
  HYDROGEN_OPERATOR: true, AIR_CARRIER: true, AIRPORT: true, AIR_TRAFFIC_CONTROL: true, RAIL_INFRASTRUCTURE_MANAGER: true,
  RAILWAY_UNDERTAKING: true, WATER_TRANSPORT_COMPANY: true, PORT_MANAGING_BODY: true, VESSEL_TRAFFIC_SERVICE: true,
  ROAD_TRAFFIC_AUTHORITY: true, INTELLIGENT_TRANSPORT_SYSTEMS: true, CREDIT_INSTITUTION: true, TRADING_VENUE: true,
  CENTRAL_COUNTERPARTY: true, HEALTHCARE_PROVIDER: true, EU_REFERENCE_LABORATORY: true, MEDICINAL_PRODUCT_RESEARCH: true,
  DRINKING_WATER: true, WASTE_WATER: true, INTERNET_EXCHANGE_POINT: true, DNS_SERVICE_PROVIDER: true,
  TLD_NAME_REGISTRY: true, CLOUD_COMPUTING_PROVIDER: true, DATA_CENTRE_PROVIDER: true, CONTENT_DELIVERY_NETWORK: true,
  QUALIFIED_TRUST_SERVICE_PROVIDER: true, TRUST_SERVICE_PROVIDER: true, PUBLIC_ELECTRONIC_COMMUNICATIONS_NETWORK: true,
  PUBLIC_ELECTRONIC_COMMUNICATIONS_SERVICE: true, MANAGED_SERVICE_PROVIDER: true,
  MANAGED_SECURITY_SERVICE_PROVIDER: true, SPACE_GROUND_INFRASTRUCTURE: true, POSTAL_COURIER: true,
  WASTE_MANAGEMENT: true, CHEMICALS: true, FOOD: true, MEDICAL_DEVICES: true, ELECTRONICS_MANUFACTURING: true,
  ELECTRICAL_EQUIPMENT_MANUFACTURING: true, MACHINERY_MANUFACTURING: true, MOTOR_VEHICLE_MANUFACTURING: true,
  OTHER_TRANSPORT_EQUIPMENT_MANUFACTURING: true, ONLINE_MARKETPLACE: true, ONLINE_SEARCH_ENGINE: true,
  SOCIAL_NETWORK_PLATFORM: true, RESEARCH_ORGANISATION: true,
}
const CONTRACT_TYPES = Object.keys(CONTRACT_TYPE_SET)

const FORM: ScopeForm = {
  employees: '120',
  turnover: '18 500 000',
  entityTypes: ['MOTOR_VEHICLE_MANUFACTURING'],
  processesPersonalData: true,
  usesAi: false,
}

describe('ENTITY_TYPE_GROUPS', () => {
  it('lists every entity type of the contract exactly once', () => {
    const ids = ENTITY_TYPE_GROUPS.flatMap((g) => g.types.map((t) => t.id))

    expect([...ids].sort()).toEqual([...CONTRACT_TYPES].sort())
  })
})

describe('suggestedGroups', () => {
  it('narrows to the subsector when the organization registered one', () => {
    expect(suggestedGroups('energia', 'gas').map((g) => g.label)).toEqual(['Gás'])
  })

  it('offers every group of the sector when there is no subsector', () => {
    expect(suggestedGroups('transportes', null).map((g) => g.subsector)).toEqual(['aereo', 'ferroviario', 'maritimo', 'rodoviario'])
  })

  it('offers nothing for "outro" or no sector', () => {
    expect(suggestedGroups('outro', null)).toEqual([])
    expect(suggestedGroups(undefined)).toEqual([])
  })
})

describe('preselectedTypes', () => {
  it('ticks the only type of the sector', () => {
    expect(preselectedTypes(suggestedGroups('industria', 'automoveis'))).toEqual(['MOTOR_VEHICLE_MANUFACTURING'])
  })

  it('ticks nothing when the user has to choose', () => {
    expect(preselectedTypes(suggestedGroups('infra_digitais'))).toEqual([])
  })
})

describe('parseWholeNumber', () => {
  it.each([['18 500 000', 18500000], ['18.500.000', 18500000], ['0', 0], [' 120 ', 120]])('reads %j', (input, expected) => {
    expect(parseWholeNumber(input)).toBe(expected)
  })

  it.each(['', 'abc', '-5', '1,5', '99999999999999999999'])('rejects %j', (input) => {
    expect(parseWholeNumber(input)).toBeNull()
  })
})

describe('validateScope', () => {
  it('accepts a complete form, with no entity type ticked', () => {
    expect(validateScope({ ...FORM, entityTypes: [] })).toEqual({})
  })

  it('asks for the size and both yes/no answers', () => {
    expect(Object.keys(validateScope({ employees: '', turnover: 'x', entityTypes: [], processesPersonalData: null, usesAi: null })))
      .toEqual(['employees', 'turnover', 'processesPersonalData', 'usesAi'])
  })
})

describe('toApplicabilityInput', () => {
  it('sends the numbers and answers the way the contract expects', () => {
    expect(toApplicabilityInput(FORM)).toEqual({
      size: { employees: 120, annualTurnoverEur: 18500000 },
      nis2: { entityTypes: ['MOTOR_VEHICLE_MANUFACTURING'] },
      gdpr: { processesPersonalData: true },
      aiAct: { usesAiSystems: false },
    })
  })
})
